import type {
  ConversationView,
  HdraApi,
  MediaUrl,
  MediaVariant,
  MemberView,
  SummaryResult,
  UploadTarget,
  UserSummary,
} from '../core/api'
import type { WebSocketLike } from '../core/chatSocket'
import type { MessageView, SyncResponse } from '../core/protocol'

/** A WebSocket the test drives: it records what the client sends and lets the test play the server. */
export class FakeSocket implements WebSocketLike {
  static all: FakeSocket[] = []
  readonly url: string
  readonly sent: Array<Record<string, unknown>> = []
  closedWith: number | null = null
  onopen: ((event: Event) => void) | null = null
  onmessage: ((event: MessageEvent) => void) | null = null
  onclose: ((event: CloseEvent) => void) | null = null

  constructor(url: string) {
    this.url = url
    FakeSocket.all.push(this)
  }

  static latest(): FakeSocket {
    return FakeSocket.all[FakeSocket.all.length - 1]
  }

  send(data: string): void {
    this.sent.push(JSON.parse(data) as Record<string, unknown>)
  }

  close(code = 1000): void {
    this.closedWith = code
  }

  open(): void {
    this.onopen?.(new Event('open'))
  }

  receive(frame: unknown): void {
    this.onmessage?.(new MessageEvent('message', { data: JSON.stringify(frame) }))
  }

  /** The server or the network closes it. */
  drop(code: number): void {
    this.onclose?.(new CloseEvent('close', { code }))
  }

  types(): unknown[] {
    return this.sent.map((f) => f.type)
  }
}

export function view(seq: number, senderId = 'amina'): MessageView {
  return {
    seq,
    senderId,
    clientMsgId: `c-${seq}`,
    type: 'TEXT',
    body: `m${seq}`,
    unreadable: false,
    createdAt: new Date(1_000 * seq).toISOString(),
    deleted: false,
  }
}

/** Story 4.4: the event that `senderId` deleted `targetSeq`, as sync returns it (no body). */
export function deleteView(seq: number, targetSeq: number, senderId = 'amina'): MessageView {
  return {
    ...view(seq, senderId),
    clientMsgId: `delete:${targetSeq}`,
    type: 'DELETE',
    body: null,
    targetSeq,
  }
}

/** Story 4.4: a deleted message as sync returns it: original type, no body, no media. */
export function tombstoneView(seq: number, senderId = 'amina', type = 'TEXT'): MessageView {
  return { ...view(seq, senderId), type, body: null, deleted: true }
}

export function syncOf(
  conversations: Array<{ id: string; seqs: number[]; hasMore?: boolean }>,
  hasMore = false,
): SyncResponse {
  return {
    hasMore,
    conversations: conversations.map((c) => ({
      conversationId: c.id,
      lastSeq: c.seqs.length ? c.seqs[c.seqs.length - 1] : 0,
      messages: c.seqs.map((s) => view(s)),
      hasMore: c.hasMore ?? false,
      readState: { myLastReadSeq: null, members: [] },
    })),
  }
}

/** A promise the test settles by hand, to hold a sync in flight. */
export function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (error: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

/** A conversation as GET /conversations returns it; DIRECT between `me` and `peer` unless members are given. */
export function conversation(
  id: string,
  options: Partial<ConversationView> & { peer?: string; me?: string } = {},
): ConversationView {
  const me = options.me ?? 'youssef'
  const peer = options.peer ?? 'amina'
  return {
    id,
    type: options.type ?? 'DIRECT',
    title: options.title ?? null,
    members: options.members ?? [
      { userId: me, role: 'MEMBER', name: me[0].toUpperCase() + me.slice(1) },
      { userId: peer, role: 'MEMBER', name: peer[0].toUpperCase() + peer.slice(1) },
    ],
    lastSeq: options.lastSeq ?? 0,
    updatedAt: options.updatedAt ?? '2026-12-10T10:00:00Z',
    ...(options.summaryEnabled !== undefined && { summaryEnabled: options.summaryEnabled }),
  }
}

/** The REST API as a test plays it: what it answers and what it was asked. */
export class FakeApi implements HdraApi {
  list: ConversationView[] = []
  users: UserSummary[] = []
  listCalls = 0
  searches: string[] = []
  started: string[] = []
  presigns: Array<{ conversationId: string; mime: string; size: number }> = []
  mediaCalls: string[] = []
  failNext: Error | null = null
  /** Story 4.4: `${conversationId}/${seq}` per DELETE asked. */
  deletes: string[] = []
  /** Story 4.4: how each DELETE answers, in order: an error to throw, else 204. */
  deleteAnswers: Array<Error | Promise<void>> = []

  async conversations(): Promise<ConversationView[]> {
    this.listCalls++
    if (this.failNext) {
      const error = this.failNext
      this.failNext = null
      throw error
    }
    return this.list.map((c) => structuredClone(c))
  }

  async startDirect(peerId: string): Promise<ConversationView> {
    this.started.push(peerId)
    if (this.failNext) {
      const error = this.failNext
      this.failNext = null
      throw error
    }
    const found = this.list.find(
      (c) => c.type === 'DIRECT' && c.members.some((m) => m.userId === peerId),
    )
    if (found) return structuredClone(found)
    const created = conversation(`d-${peerId}`.padEnd(24, '0'), { peer: peerId })
    this.list.push(created)
    return structuredClone(created)
  }

  async searchUsers(q: string): Promise<UserSummary[]> {
    this.searches.push(q)
    return this.users.filter((u) => u.name.toLowerCase().startsWith(q.trim().toLowerCase()))
  }
  async presign(conversationId: string, mime: string, size: number): Promise<UploadTarget> {
    this.presigns.push({ conversationId, mime, size })
    if (this.failNext) {
      const error = this.failNext
      this.failNext = null
      throw error
    }
    return {
      mediaId: `m${this.presigns.length}`,
      uploadUrl: `https://s3.test/up/${this.presigns.length}`,
      method: 'PUT',
      headers: { 'Content-Type': mime },
      expiresAt: Date.now() + 600_000,
    }
  }

  async mediaUrl(
    conversationId: string,
    mediaId: string,
    variant: MediaVariant,
  ): Promise<MediaUrl> {
    this.mediaCalls.push(`${conversationId}/${mediaId}/${variant}`)
    return { url: `https://s3.test/${mediaId}/${variant}`, expiresAt: Date.now() + 600_000 }
  }

  /** Story 5.1: what GET /flags answers (an Error rejects). */
  flagList: string[] | Error = []
  flagCalls = 0
  /** Story 5.2: `${conversationId}=${enabled}` per PATCH asked; each answers from `settingAnswers` (an error throws). */
  settings: string[] = []
  settingAnswers: Array<Error | Promise<void>> = []
  /** Story 5.2: `${conversationId}@${afterSeq}` per summary asked; each answers from `summaryAnswers` in order. */
  summaries: string[] = []
  summaryAnswers: Array<SummaryResult | Error | Promise<SummaryResult>> = []

  async flags(): Promise<string[]> {
    this.flagCalls++
    if (this.flagList instanceof Error) throw this.flagList
    return [...this.flagList]
  }

  async setSummaryEnabled(conversationId: string, enabled: boolean): Promise<ConversationView> {
    this.settings.push(`${conversationId}=${enabled}`)
    const answer = this.settingAnswers.shift()
    if (answer instanceof Error) throw answer
    await answer
    const found = this.list.find((c) => c.id === conversationId)
    if (!found) throw new Error(`no conversation ${conversationId}`)
    found.summaryEnabled = enabled
    return structuredClone(found)
  }

  /** Story 7.1: what each group change asked; each answers from `groupAnswers` in order (an error throws). */
  groupCalls: string[] = []
  groupAnswers: Array<Error | Promise<void>> = []

  private async groupAnswer(call: string): Promise<void> {
    this.groupCalls.push(call)
    const answer = this.groupAnswers.shift()
    if (answer instanceof Error) throw answer
    await answer
  }

  private member(userId: string, role: MemberView['role'] = 'MEMBER'): MemberView {
    const name = this.users.find((u) => u.id === userId)?.name ?? userId
    return { userId, role, name }
  }

  async createGroup(title: string, memberIds: string[]): Promise<ConversationView> {
    await this.groupAnswer(`create ${title}: ${memberIds.join(',')}`)
    const created = conversation(`g-${this.groupCalls.length}`.padEnd(24, '0'), {
      type: 'GROUP',
      title,
      members: [this.member('youssef', 'ADMIN'), ...memberIds.map((id) => this.member(id))],
    })
    this.list.push(created)
    return structuredClone(created)
  }

  async changeMembers(
    conversationId: string,
    change: { add?: string[]; remove?: string[] },
  ): Promise<ConversationView> {
    const add = change.add ?? []
    const remove = change.remove ?? []
    await this.groupAnswer(`members ${conversationId} +${add.join(',')} -${remove.join(',')}`)
    const found = this.list.find((c) => c.id === conversationId)!
    found.members = [
      ...found.members.filter((m) => !remove.includes(m.userId)),
      ...add.map((id) => this.member(id)),
    ]
    const answer = structuredClone(found)
    // GET /conversations lists only what I am in.
    if (remove.includes('youssef')) this.list = this.list.filter((c) => c !== found)
    return answer
  }

  async makeAdmin(conversationId: string, userId: string): Promise<ConversationView> {
    await this.groupAnswer(`admin ${conversationId} ${userId}`)
    const found = this.list.find((c) => c.id === conversationId)!
    found.members = found.members.map((m) => (m.userId === userId ? { ...m, role: 'ADMIN' } : m))
    return structuredClone(found)
  }

  async summarise(conversationId: string, afterSeq?: number): Promise<SummaryResult> {
    this.summaries.push(`${conversationId}@${afterSeq}`)
    const answer = this.summaryAnswers.shift()
    if (answer instanceof Error) throw answer
    if (!answer) throw new Error('no summary answer set')
    return answer
  }

  async deleteMessage(conversationId: string, seq: number): Promise<void> {
    this.deletes.push(`${conversationId}/${seq}`)
    const answer = this.deleteAnswers.shift()
    if (answer instanceof Error) throw answer
    await answer
  }
}
