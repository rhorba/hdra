import type { HdraDb, ReadStateRow, StoredMessage } from './db'
import type { ConversationSync, MessageView, ReceiptKind, SyncResponse } from './protocol'
import { MAX_CURSORS, type SyncFetch } from './sync'

/** Pages of one sync run before giving up until the next trigger (each page brings up to 1000 messages). */
const MAX_PAGES = 20

/**
 * How long syncs must keep missing a seq before it counts as a legal gap. A seq can be reserved but not yet stored
 * while a later one is (two members sending at once); skipping it at once would lose it for good if its live push
 * were lost too (3.2 review). Measured on this device's clock only, so clock skew with the server does not matter.
 */
export const HOLE_GRACE_MS = 30_000

export interface MessageStoreOptions {
  now?: () => number
}

/**
 * ADR-5 MessageStore with gap repair (system design §sync, test strategy gate 5). Messages are kept by
 * (conversation, seq). Each conversation's cursor is the highest seq held with nothing missing below it. A message
 * above cursor + 1 means something was missed, so the store runs a sync from its cursors; at most one sync runs at a
 * time, and gaps seen meanwhile get one follow-up only if the first did not fill them. Everything the server returns
 * at or below its last message is all there is, so a seq still missing there once {@link HOLE_GRACE_MS} has passed since
 * a sync first lacked it is a legal gap, and the cursor moves past it. Below the first message of a conversation the
 * client sent no cursor for, the server started from the join point, so nothing there is missing.
 */
export class MessageStore {
  private readonly db: HdraDb
  private readonly fetchSync: SyncFetch
  private readonly me: string
  private readonly listeners = new Set<(conversationId: string) => void>()
  private readonly gaps = new Set<string>()
  /** `${conversationId}:${seq}` → when a sync first came back without it. */
  private readonly holes = new Map<string, number>()
  private readonly now: () => number
  private chain: Promise<unknown> = Promise.resolve()
  private syncing: Promise<void> | null = null
  private followUp: 'none' | 'gaps' | 'full' = 'none'

  constructor(db: HdraDb, fetchSync: SyncFetch, me: string, options: MessageStoreOptions = {}) {
    this.db = db
    this.fetchSync = fetchSync
    this.me = me
    this.now = options.now ?? Date.now
  }

  /** Called with a conversation id whenever its messages, cursor or read state change. */
  onChange(listener: (conversationId: string) => void): () => void {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }

  /** A live message or the ack of one of ours. A repeat is ignored; a gap starts a sync. */
  async receive(message: StoredMessage): Promise<void> {
    const gap = await this.serial(async () => {
      const known = await this.db.messages.get([message.conversationId, message.seq])
      if (!known) await this.db.messages.put(message)
      const cursor = await this.advance(message.conversationId, 0)
      if (!known) this.emit(message.conversationId)
      return message.seq > cursor
    })
    if (gap) {
      this.gaps.add(message.conversationId)
      await this.requestSync('gaps')
    }
  }

  /** A receipt frame: cursors only rise; READ implies DELIVERED (system design §protocol). */
  applyReceipt(conversationId: string, userId: string, upToSeq: number, kind: ReceiptKind) {
    return this.serial(async () => {
      const row: ReadStateRow = (await this.db.readState.get(conversationId)) ?? {
        conversationId,
        myLastReadSeq: null,
        members: [],
      }
      if (userId === this.me) {
        if (kind === 'READ') row.myLastReadSeq = Math.max(row.myLastReadSeq ?? 0, upToSeq)
      } else {
        let member = row.members.find((m) => m.userId === userId)
        if (!member) {
          member = { userId, lastDeliveredSeq: null, lastReadSeq: null }
          row.members.push(member)
        }
        member.lastDeliveredSeq = Math.max(member.lastDeliveredSeq ?? 0, upToSeq)
        if (kind === 'READ') member.lastReadSeq = Math.max(member.lastReadSeq ?? 0, upToSeq)
      }
      await this.db.readState.put(row)
      this.emit(conversationId)
    })
  }

  /**
   * Sync from the current cursors: on every (re)connect and periodically (`full`), or for gaps. While one runs,
   * a further request is folded into a single follow-up.
   */
  requestSync(reason: 'gaps' | 'full' = 'full'): Promise<void> {
    if (this.syncing) {
      if (reason === 'full' || this.followUp === 'none') this.followUp = reason
      return this.syncing
    }
    this.syncing = this.runSyncs().finally(() => {
      this.syncing = null
    })
    return this.syncing
  }

  messages(conversationId: string): Promise<StoredMessage[]> {
    return this.db.messages.where('conversationId').equals(conversationId).sortBy('seq')
  }

  async cursor(conversationId: string): Promise<number> {
    return (await this.db.cursors.get(conversationId))?.seq ?? 0
  }

  readState(conversationId: string): Promise<ReadStateRow | undefined> {
    return this.db.readState.get(conversationId)
  }

  private async runSyncs(): Promise<void> {
    let run = true
    while (run) {
      this.followUp = 'none'
      await this.syncPages()
      const next = this.followUp as 'none' | 'gaps' | 'full'
      run = next === 'full' || (next === 'gaps' && this.gaps.size > 0)
    }
  }

  private async syncPages(): Promise<void> {
    for (let page = 0; page < MAX_PAGES; page++) {
      const rows = await this.db.cursors.limit(MAX_CURSORS).toArray()
      const sent = new Set(rows.map((r) => r.conversationId))
      const gapsAsked = [...this.gaps]
      const response: SyncResponse = await this.fetchSync(
        Object.fromEntries(rows.map((r) => [r.conversationId, r.seq])),
      )
      await this.serial(async () => {
        for (const conversation of response.conversations) {
          await this.apply(conversation, sent.has(conversation.conversationId))
        }
      })
      if (!response.hasMore) {
        // A complete answer without a conversation whose gap was known when asking: the caller is no longer in
        // it, so that gap will never fill. Gaps seen after the request left are not judged by this answer.
        const answered = new Set(response.conversations.map((c) => c.conversationId))
        for (const id of gapsAsked) if (!answered.has(id)) this.gaps.delete(id)
        return
      }
    }
  }

  private async apply(sync: ConversationSync, hadCursor: boolean): Promise<void> {
    const id = sync.conversationId
    const incoming = sync.messages.map((view) => fromView(id, view))
    const held = await this.db.messages.bulkGet(
      incoming.map((m) => [id, m.seq] as [string, number]),
    )
    await this.db.messages.bulkPut(incoming.filter((_, i) => !held[i]))
    const top = incoming.length > 0 ? incoming[incoming.length - 1].seq : 0
    const floor = !hadCursor && incoming.length > 0 ? incoming[0].seq - 1 : 0
    let cursor = await this.advance(id, floor)
    // Holes below the last message returned: legal once syncs have lacked them for the grace period.
    while (cursor < top) {
      const key = `${id}:${cursor + 1}`
      const since = this.holes.get(key)
      if (since === undefined) {
        this.holes.set(key, this.now())
        break
      }
      if (this.now() - since < HOLE_GRACE_MS) break
      this.holes.delete(key)
      cursor = await this.advance(id, cursor + 1)
    }
    const above = await this.db.messages
      .where('[conversationId+seq]')
      .between([id, cursor + 1], [id, Infinity])
      .first()
    if (!above) this.gaps.delete(id)
    await this.mergeReadState(id, sync.readState)
    this.emit(id)
  }

  /** Cursors only rise: a live receipt applied while this sync was in flight must not be undone by it. */
  private async mergeReadState(conversationId: string, incoming: ConversationSync['readState']) {
    const stored = await this.db.readState.get(conversationId)
    const max = (a: number | null | undefined, b: number | null) =>
      a == null ? b : b == null ? a : Math.max(a, b)
    await this.db.readState.put({
      conversationId,
      myLastReadSeq: max(stored?.myLastReadSeq, incoming.myLastReadSeq),
      // The server's list is the current membership: a member who left drops out.
      members: incoming.members.map((m) => {
        const old = stored?.members.find((o) => o.userId === m.userId)
        return {
          userId: m.userId,
          lastDeliveredSeq: max(old?.lastDeliveredSeq, m.lastDeliveredSeq),
          lastReadSeq: max(old?.lastReadSeq, m.lastReadSeq),
        }
      }),
    })
  }

  /** Raises the cursor to at least `floor`, then over every seq held right after it; returns the new cursor. */
  private async advance(conversationId: string, floor: number): Promise<number> {
    const before = await this.cursor(conversationId)
    let cursor = Math.max(before, floor)
    while (await this.db.messages.get([conversationId, cursor + 1])) cursor++
    if (cursor > before) await this.db.cursors.put({ conversationId, seq: cursor })
    return cursor
  }

  /** Store changes run one at a time, so two frames never race on a cursor. */
  private serial<T>(work: () => Promise<T>): Promise<T> {
    const run = this.chain.then(work, work)
    this.chain = run.catch(() => undefined)
    return run
  }

  private emit(conversationId: string): void {
    for (const listener of this.listeners) listener(conversationId)
  }
}

function fromView(conversationId: string, view: MessageView): StoredMessage {
  return {
    conversationId,
    seq: view.seq,
    senderId: view.senderId,
    clientMsgId: view.clientMsgId,
    body: view.body,
    unreadable: view.unreadable,
    ts: Date.parse(view.createdAt),
    ...(view.media ? { media: view.media } : {}),
  }
}
