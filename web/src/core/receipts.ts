import type { MessageStore } from './messageStore'
import type { ClientFrame } from './protocol'

/** Receipts wait this long so a burst of messages (or a sync page) costs one frame per conversation. */
export const RECEIPT_DELAY_MS = 300

export interface ReceiptSenderOptions {
  delayMs?: number
}

/**
 * Story 3.3: tells the server how far this device has received (DELIVERED) and read (READ), per conversation, up to
 * the store's cursor: the highest seq held with nothing missing below it. Values only rise. A frame the socket
 * cannot take (offline) is kept and tried again on the next flush; the client flushes on every connect.
 */
export class ReceiptSender {
  private readonly store: MessageStore
  private readonly send: (frame: ClientFrame) => boolean
  private readonly me: string
  private readonly delayMs: number
  private readonly delivered = new Map<string, number>()
  private readonly read = new Map<string, number>()
  private readonly toDeliver = new Set<string>()
  private readonly toRead = new Set<string>()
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

  /** The user is looking at this conversation (open and the tab visible). */
  markRead(conversationId: string): void {
    this.toRead.add(conversationId)
    this.schedule()
  }

  /** Sends what is due now; one flush at a time. */
  flush(): Promise<void> {
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    this.chain = this.chain.then(() => this.run()).catch(() => undefined)
    return this.chain
  }

  stop(): void {
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
  }

  private schedule(): void {
    this.timer ??= setTimeout(() => void this.flush(), this.delayMs)
  }

  private async run(): Promise<void> {
    for (const conversationId of [...this.toDeliver]) {
      const upTo = await this.store.cursor(conversationId)
      if (upTo <= (this.delivered.get(conversationId) ?? 0)) {
        this.toDeliver.delete(conversationId)
      } else if (this.send({ type: 'receipt', conversationId, upToSeq: upTo, kind: 'DELIVERED' })) {
        this.delivered.set(conversationId, upTo)
        this.toDeliver.delete(conversationId)
      }
    }
    for (const conversationId of [...this.toRead]) {
      const upTo = await this.store.cursor(conversationId)
      const state = await this.store.readState(conversationId)
      const already = Math.max(state?.myLastReadSeq ?? 0, this.read.get(conversationId) ?? 0)
      if (upTo <= already) {
        this.toRead.delete(conversationId)
      } else if (this.send({ type: 'receipt', conversationId, upToSeq: upTo, kind: 'READ' })) {
        this.read.set(conversationId, upTo)
        // READ implies DELIVERED on the server; record both here so this device's unread count drops at once.
        this.delivered.set(conversationId, Math.max(this.delivered.get(conversationId) ?? 0, upTo))
        this.toRead.delete(conversationId)
        await this.store.applyReceipt(conversationId, this.me, upTo, 'READ')
      }
    }
  }
}
