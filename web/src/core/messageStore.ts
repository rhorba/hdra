import type { Table } from 'dexie'
import {
  isDeleteEvent,
  type CursorRow,
  type HdraDb,
  type ReadStateRow,
  type StoredMessage,
} from './db'
import type { ConversationSync, MessageView, ReceiptKind, SyncResponse } from './protocol'
import { MAX_CURSORS, type SyncFetch } from './sync'

/** The tables a store write changes, bound to its transaction. */
interface Tx {
  messages: Table<StoredMessage, [string, number]>
  cursors: Table<CursorRow, string>
  readState: Table<ReadStateRow, string>
}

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
  private readonly mediaListeners = new Set<(conversationId: string, mediaId: string) => void>()
  /** Images deleted in the running write, reported once it commits. */
  private gone: Array<[conversationId: string, mediaId: string]> = []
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

  /**
   * Story 4.4: called when a held image is deleted, so its cached URLs and local preview can be released. Not called
   * for an image stored already deleted: nothing of it was ever shown.
   */
  onMediaGone(listener: (conversationId: string, mediaId: string) => void): () => void {
    this.mediaListeners.add(listener)
    return () => this.mediaListeners.delete(listener)
  }

  /**
   * A live message or the ack of one of ours. A repeat is ignored (it never undoes a delete); a gap starts a sync.
   * A DELETE event is stored like any message, so it fills its seq.
   */
  async receive(message: StoredMessage): Promise<void> {
    const gap = await this.serial(async () => {
      const { changed, cursor } = await this.write(async (t) => ({
        changed: await this.store(t, message.conversationId, [message]),
        cursor: await this.advance(t, message.conversationId, 0),
      }))
      if (changed) this.emit(message.conversationId)
      return message.seq > cursor
    })
    if (gap) {
      this.gaps.add(message.conversationId)
      await this.requestSync('gaps')
    }
  }

  /**
   * Story 4.4: the server took my delete (204). The DELETE event that follows does the same; whichever comes first
   * wins and the other changes nothing.
   */
  markDeleted(conversationId: string, seq: number): Promise<void> {
    return this.serial(async () => {
      const changed = await this.write(async (t) => {
        const row = await t.messages.get([conversationId, seq])
        if (!row || row.deleted || isDeleteEvent(row)) return false
        await this.bury(t, row)
        return true
      })
      if (changed) this.emit(conversationId)
    })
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
    // Hole and gap bookkeeping is staged inside the transaction and kept only once it commits.
    const settle = await this.write((t) => this.applyRows(t, sync, hadCursor))
    settle()
    this.emit(sync.conversationId)
  }

  /** Returns the in-memory hole/gap changes to make once the write commits; an aborted write leaves them as they were. */
  private async applyRows(t: Tx, sync: ConversationSync, hadCursor: boolean): Promise<() => void> {
    const id = sync.conversationId
    const incoming = sync.messages.map((view) => fromView(id, view))
    await this.store(t, id, incoming)
    const top = incoming.length > 0 ? incoming[incoming.length - 1].seq : 0
    const floor = !hadCursor && incoming.length > 0 ? incoming[0].seq - 1 : 0
    let cursor = await this.advance(t, id, floor)
    const seen: Array<[key: string, at: number]> = []
    const passed: string[] = []
    // Holes below the last message returned: legal once syncs have lacked them for the grace period.
    while (cursor < top) {
      const key = `${id}:${cursor + 1}`
      const since = this.holes.get(key)
      if (since === undefined) {
        seen.push([key, this.now()])
        break
      }
      if (this.now() - since < HOLE_GRACE_MS) break
      passed.push(key)
      cursor = await this.advance(t, id, cursor + 1)
    }
    const above = await t.messages
      .where('[conversationId+seq]')
      .between([id, cursor + 1], [id, Infinity])
      .first()
    await this.mergeReadState(t, id, sync.readState)
    return () => {
      for (const [key, at] of seen) this.holes.set(key, at)
      for (const key of passed) this.holes.delete(key)
      if (!above) this.gaps.delete(id)
    }
  }

  /** Cursors only rise: a live receipt applied while this sync was in flight must not be undone by it. */
  private async mergeReadState(
    t: Tx,
    conversationId: string,
    incoming: ConversationSync['readState'],
  ) {
    const stored = await t.readState.get(conversationId)
    const max = (a: number | null | undefined, b: number | null) =>
      a == null ? b : b == null ? a : Math.max(a, b)
    await t.readState.put({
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

  /**
   * Stores new messages of one conversation and applies deletes whatever the order (story 4.4): a message some held
   * or incoming DELETE event targets is stored as a tombstone, and a held message an incoming event or tombstone
   * deletes is buried. A held row is never overwritten otherwise. Returns whether any row changed.
   */
  private async store(t: Tx, conversationId: string, incoming: StoredMessage[]): Promise<boolean> {
    if (incoming.length === 0) return false
    const key = (seq: number) => [conversationId, seq] as [string, number]
    const held = await t.messages.bulkGet(incoming.map((m) => key(m.seq)))
    const seqs = incoming.map((m) => m.seq)
    const events = await t.messages
      .where('[conversationId+targetSeq]')
      .between(key(Math.min(...seqs)), key(Math.max(...seqs)), true, true)
      .toArray()
    const targeted = new Set([...events, ...incoming].map((m) => m.targetSeq))
    const fresh = incoming
      .filter((_, i) => !held[i])
      .map((m) => (m.deleted || (!isDeleteEvent(m) && targeted.has(m.seq)) ? tombstone(m) : m))
    await t.messages.bulkPut(fresh)
    let changed = fresh.length > 0
    const doomed = new Set(
      incoming.flatMap((m) =>
        m.deleted ? [m.seq] : isDeleteEvent(m) && m.targetSeq !== undefined ? [m.targetSeq] : [],
      ),
    )
    const rows = await t.messages.bulkGet([...doomed].map(key))
    for (const row of rows) {
      if (row && !row.deleted && !isDeleteEvent(row)) {
        await this.bury(t, row)
        changed = true
      }
    }
    return changed
  }

  /** Turns a held message into a tombstone; its image is reported gone once the write commits. */
  private async bury(t: Tx, row: StoredMessage): Promise<void> {
    await t.messages.put(tombstone(row))
    if (row.media) this.gone.push([row.conversationId, row.media.id])
  }

  /**
   * One Dexie read-write transaction over the tables the store changes, so the check-then-write of {@link store} and
   * the cursor move are atomic across tabs too (serial() only orders this tab). The work gets the tables bound to the
   * transaction: a native await between helpers can drop Dexie's implicit transaction zone. Only Dexie work may run
   * inside; listeners are called after it commits.
   */
  private async write<T>(work: (t: Tx) => Promise<T>): Promise<T> {
    this.gone = []
    const result = await this.db.transaction(
      'rw',
      this.db.messages,
      this.db.cursors,
      this.db.readState,
      (tx) =>
        work({
          messages: tx.table('messages'),
          cursors: tx.table('cursors'),
          readState: tx.table('readState'),
        }),
    )
    const gone = this.gone
    this.gone = []
    for (const [conversationId, mediaId] of gone) {
      for (const listener of this.mediaListeners) listener(conversationId, mediaId)
    }
    return result
  }

  /** Raises the cursor to at least `floor`, then over every seq held right after it; returns the new cursor. */
  private async advance(t: Tx, conversationId: string, floor: number): Promise<number> {
    const before = (await t.cursors.get(conversationId))?.seq ?? 0
    let cursor = Math.max(before, floor)
    while (await t.messages.get([conversationId, cursor + 1])) cursor++
    if (cursor > before) await t.cursors.put({ conversationId, seq: cursor })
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
    type: view.type,
    body: view.body,
    unreadable: view.unreadable,
    ts: Date.parse(view.createdAt),
    ...(view.media ? { media: view.media } : {}),
    ...(view.targetSeq !== undefined && view.targetSeq !== null
      ? { targetSeq: view.targetSeq }
      : {}),
    ...(view.deleted ? { deleted: true } : {}),
  }
}

/** Story 4.4: what is left of a deleted message: who sent it, when, and its type; never its body or image. */
function tombstone(message: StoredMessage): StoredMessage {
  const { media: _media, ...rest } = message
  return { ...rest, body: null, unreadable: false, deleted: true }
}
