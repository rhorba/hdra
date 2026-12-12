import type { HdraDb, OutboxEntry } from './db'
import type { ClientFrame, ErrorCode, MediaRef } from './protocol'

/** The server's limits (system design §protocol): body 1–4000 chars, not blank. */
export const MAX_BODY_CHARS = 4_000

export interface OutboxOptions {
  newId?: () => string
  now?: () => number
  retryMs?: number
}

/**
 * ADR-5 OutboxQueue: sends waiting for an ack, kept in IndexedDB so they survive a reload. Every send and resend of
 * one message carries the same clientMsgId, so the server stores it once and answers repeats with the original ack.
 */
export class OutboxQueue {
  private readonly db: HdraDb
  private readonly send: (frame: ClientFrame) => boolean
  private readonly newId: () => string
  private readonly now: () => number
  private readonly retryMs: number
  private lastCreated = 0
  private retryTimer: ReturnType<typeof setTimeout> | null = null

  constructor(db: HdraDb, send: (frame: ClientFrame) => boolean, options: OutboxOptions = {}) {
    this.db = db
    this.send = send
    this.newId = options.newId ?? (() => crypto.randomUUID())
    this.now = options.now ?? Date.now
    this.retryMs = options.retryMs ?? 3_000
  }

  /** Queues a text message and sends it now if the socket is up. */
  async enqueue(conversationId: string, body: string): Promise<OutboxEntry> {
    if (body.trim() === '' || body.length > MAX_BODY_CHARS) {
      throw new RangeError(`A message is 1 to ${MAX_BODY_CHARS} characters and not blank`)
    }
    return this.queue({ clientMsgId: this.newId(), conversationId, body })
  }

  /**
   * Story 4.1: queues an image whose bytes are already uploaded as `media.id`. Only the send frame is retried; the
   * upload itself is never queued (no offline image outbox, YAGNI).
   */
  enqueueImage(
    conversationId: string,
    media: MediaRef,
    clientMsgId = this.newId(),
  ): Promise<OutboxEntry> {
    return this.queue({ clientMsgId, conversationId, body: '', media })
  }

  /** A fresh client message id, for a caller that needs it before the entry exists (an image still uploading). */
  nextId(): string {
    return this.newId()
  }

  private async queue(
    fields: Pick<OutboxEntry, 'clientMsgId' | 'conversationId' | 'body' | 'media'>,
  ) {
    // Strictly increasing, so messages go out in the order they were written even within one millisecond.
    const createdAt = Math.max(this.now(), this.lastCreated + 1)
    this.lastCreated = createdAt
    const entry: OutboxEntry = { ...fields, createdAt, state: 'pending' }
    if (!entry.media) delete entry.media
    await this.db.outbox.put(entry)
    this.transmit(entry)
    return entry
  }

  /** Resends everything pending, oldest first; called on every authenticated connect. */
  async flush(): Promise<void> {
    const pending = await this.db.outbox
      .orderBy('createdAt')
      .filter((e) => e.state === 'pending')
      .toArray()
    for (const entry of pending) {
      if (!this.transmit(entry)) return
    }
  }

  /** The entry the ack settles, removed from the queue; undefined for a repeat ack. */
  async ack(clientMsgId: string): Promise<OutboxEntry | undefined> {
    return this.db.transaction('rw', this.db.outbox, async () => {
      const entry = await this.db.outbox.get(clientMsgId)
      if (entry) await this.db.outbox.delete(clientMsgId)
      return entry
    })
  }

  /** UNAVAILABLE and RATE_LIMITED are retried with the same id; anything else is final for that message. */
  async error(clientMsgId: string, code: ErrorCode): Promise<void> {
    if (code === 'UNAVAILABLE' || code === 'RATE_LIMITED') {
      this.scheduleRetry()
      return
    }
    await this.db.outbox.update(clientMsgId, { state: 'failed', error: code })
  }

  /** UX "Not sent, tap to retry": a failed message goes back to pending and out again with the same id. */
  async retry(clientMsgId: string): Promise<void> {
    const entry = await this.db.outbox.get(clientMsgId)
    if (!entry || entry.state !== 'failed') return
    const again: OutboxEntry = { ...entry, state: 'pending' }
    delete again.error
    await this.db.outbox.put(again)
    this.transmit(again)
  }

  pending(): Promise<OutboxEntry[]> {
    return this.db.outbox.orderBy('createdAt').toArray()
  }

  stop(): void {
    if (this.retryTimer) clearTimeout(this.retryTimer)
    this.retryTimer = null
  }

  private scheduleRetry(): void {
    if (this.retryTimer) return
    this.retryTimer = setTimeout(() => {
      this.retryTimer = null
      void this.flush()
    }, this.retryMs)
  }

  private transmit(entry: OutboxEntry): boolean {
    const { clientMsgId, conversationId, media } = entry
    if (media) {
      return this.send({
        type: 'send',
        clientMsgId,
        conversationId,
        messageType: 'IMAGE',
        mediaId: media.id,
        w: media.w,
        h: media.h,
      })
    }
    return this.send({
      type: 'send',
      clientMsgId,
      conversationId,
      messageType: 'TEXT',
      body: entry.body,
    })
  }
}
