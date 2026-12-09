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
  }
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
