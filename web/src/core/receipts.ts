import type { MessageStore } from './messageStore'
import type { ClientFrame, ReceiptKind } from './protocol'

/** Receipts wait this long so a burst of messages (or a sync page) costs one frame per conversation. */
export const RECEIPT_DELAY_MS = 300

export interface ReceiptSenderOptions {
  delayMs?: number
}

/**
 * Story 3.3: tells the server how far this device has received (DELIVERED) and read (READ), per conversation. Both
 * stop at the store's cursor (the highest seq held with nothing missing below it) and only rise.
 *
 * READ is pinned when the user looks: {@link markRead} records the cursor at that moment, so a READ held while offline
 * never covers messages that arrived later (3.3 review). A frame the socket cannot take is kept for the next flush.
 * `send` returning true only means the socket was open, so after every reconnect {@link resendAfterReconnect} sends
 * again what this session reported; the server applies them with $max, so a repeat changes nothing.
 */
export class ReceiptSender {
  private readonly store: MessageStore
  private readonly send: (frame: ClientFrame) => boolean
  private readonly me: string
  private readonly delayMs: number
  /** Highest value reported this session, per kind and conversation. */
  private readonly sent: Record<ReceiptKind, Map<string, number>> = {
    DELIVERED: new Map(),
    READ: new Map(),
  }
  private readonly toDeliver = new Set<string>()
  /** Conversation → the READ value pinned when the user looked. */
  private readonly toRead = new Map<string, number>()
  private timer: ReturnType<typeof setTimeout> | null = null
  private chain: Promise<void> = Promise.resolve()

  constructor(
    store: MessageStore,
    send: (frame: ClientFrame) => boolean,
    me: string,
    options: ReceiptSenderOptions = {},
  ) {
    this.store = store
    this.send = send
    this.me = me
    this.delayMs = options.delayMs ?? RECEIPT_DELAY_MS
  }

  /** Something arrived in this conversation. */
  noteChange(conversationId: string): void {
    this.toDeliver.add(conversationId)
    this.schedule()
  }

  /** The user is looking at this conversation now (open and the tab visible): read up to what is held now. */
  markRead(conversationId: string): Promise<void> {
    return this.serial(async () => {
      const upTo = await this.store.cursor(conversationId)
      if (upTo > (this.toRead.get(conversationId) ?? 0)) this.toRead.set(conversationId, upTo)
      this.schedule()
    })
  }

  /** After a reconnect: report again what this session reported, in case a frame died with the old socket. */
  resendAfterReconnect(): void {
    for (const kind of ['DELIVERED', 'READ'] as const) {
      for (const [conversationId, upTo] of this.sent[kind]) {
        this.send({ type: 'receipt', conversationId, upToSeq: upTo, kind })
      }
    }
  }

  /** Sends what is due now; one flush at a time. */
  flush(): Promise<void> {
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    return this.serial(() => this.run())
  }

  stop(): void {
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
  }

  private serial(work: () => Promise<void>): Promise<void> {
    this.chain = this.chain.then(work).catch(() => undefined)
    return this.chain
  }

  private schedule(): void {
    this.timer ??= setTimeout(() => void this.flush(), this.delayMs)
  }

  private report(conversationId: string, upTo: number, kind: ReceiptKind): boolean {
    if (!this.send({ type: 'receipt', conversationId, upToSeq: upTo, kind })) return false
    this.sent[kind].set(conversationId, upTo)
    return true
  }

  private async run(): Promise<void> {
    for (const conversationId of [...this.toDeliver]) {
      const upTo = await this.store.cursor(conversationId)
      const already = Math.max(
        this.sent.DELIVERED.get(conversationId) ?? 0,
        this.sent.READ.get(conversationId) ?? 0,
      )
      if (upTo <= already || this.report(conversationId, upTo, 'DELIVERED')) {
        this.toDeliver.delete(conversationId)
      }
    }
    for (const [conversationId, upTo] of [...this.toRead]) {
      const state = await this.store.readState(conversationId)
      const already = Math.max(state?.myLastReadSeq ?? 0, this.sent.READ.get(conversationId) ?? 0)
      if (upTo <= already) {
        this.toRead.delete(conversationId)
      } else if (this.report(conversationId, upTo, 'READ')) {
        this.toRead.delete(conversationId)
        // Lowers this device's unread count at once; other devices learn it from the server.
        await this.store.applyReceipt(conversationId, this.me, upTo, 'READ')
      }
    }
  }
}
