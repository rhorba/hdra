import { restApi, type HdraApi, type SummaryResult } from './api'
import type { Auth } from './auth'
import { ChatSocket, type SocketStatus } from './chatSocket'
import type { ClientConfig } from './config'
import { ConversationsRepo } from './conversations'
import { HdraDb, deviceId } from './db'
import { deleteForEveryone, type DeleteOutcome } from './deleteMessage'
import { FeatureFlags } from './flags'
import { ImageUploads, type ImageUploadsDeps } from './mediaUpload'
import { MediaUrls } from './mediaUrls'
import { MessageStore } from './messageStore'
import { OutboxQueue } from './outbox'
import type { ServerFrame } from './protocol'
import { ReceiptSender } from './receipts'
import { httpSync, type SyncFetch } from './sync'

/** Periodic sync while connected (system design §failure modes: repairs a lost live push even without a new message). */
export const PERIODIC_SYNC_MS = 60_000

export interface ClientParts {
  me: string
  db: HdraDb
  api: HdraApi
  socket: ChatSocket
  outbox: OutboxQueue
  store: MessageStore
  periodicSyncMs?: number
  receiptDelayMs?: number
  /** Tests replace the browser encoder and the PUT. */
  uploads?: Pick<ImageUploadsDeps, 'encode' | 'put' | 'urls'>
}

/**
 * Story 3.2: wires the socket, the outbox and the store for one signed-in user. On every authenticated connect it
 * resends what is pending and syncs; acks and live messages go to the store, which repairs gaps by itself.
 */
export class HdraClient {
  readonly me: string
  /** Story 3.3: the screens read it through live queries. */
  readonly db: HdraDb
  readonly api: HdraApi
  readonly store: MessageStore
  readonly outbox: OutboxQueue
  readonly conversations: ConversationsRepo
  readonly receipts: ReceiptSender
  /** Story 4.1: photos on their way, and the short-lived URLs to show stored ones. */
  readonly uploads: ImageUploads
  readonly mediaUrls: MediaUrls
  /** Story 5.1: the flags on for me, fetched on every authenticated connect. */
  readonly flags: FeatureFlags
  private readonly socket: ChatSocket
  private readonly periodicSyncMs: number
  private periodic: ReturnType<typeof setInterval> | null = null
  private readonly unsubscribe: Array<() => void> = []

  constructor(parts: ClientParts) {
    this.me = parts.me
    this.db = parts.db
    this.api = parts.api
    this.socket = parts.socket
    this.outbox = parts.outbox
    this.store = parts.store
    this.periodicSyncMs = parts.periodicSyncMs ?? PERIODIC_SYNC_MS
    this.conversations = new ConversationsRepo(parts.db, parts.api)
    this.uploads = new ImageUploads({ api: parts.api, outbox: parts.outbox, ...parts.uploads })
    this.mediaUrls = new MediaUrls(parts.api)
    this.flags = new FeatureFlags(parts.api)
    this.receipts = new ReceiptSender(parts.store, (frame) => parts.socket.send(frame), parts.me, {
      delayMs: parts.receiptDelayMs,
    })
    this.unsubscribe.push(
      this.socket.onFrame((frame) => void this.handle(frame).catch(() => undefined)),
      this.store.onChange((conversationId) => {
        this.receipts.noteChange(conversationId)
        void this.conversations.ensure(conversationId).catch(() => undefined)
      }),
      // Story 4.4: a deleted photo keeps no URL or local preview.
      this.store.onMediaGone((conversationId, mediaId) => {
        this.mediaUrls.forget(conversationId, mediaId)
        this.uploads.forgetPreview(mediaId)
      }),
    )
  }

  static async open(auth: Auth, config: ClientConfig, me: string, fetchSync?: SyncFetch) {
    const db = new HdraDb(me)
    const socket = new ChatSocket({ url: config.wsUrl, tokens: auth, deviceId: await deviceId(db) })
    const outbox = new OutboxQueue(db, (frame) => socket.send(frame))
    const store = new MessageStore(db, fetchSync ?? httpSync(config.apiUrl, auth), me)
    return new HdraClient({ me, db, api: restApi(config.apiUrl, auth), socket, outbox, store })
  }

  get status(): SocketStatus {
    return this.socket.status
  }

  onStatus(listener: (status: SocketStatus) => void): () => void {
    return this.socket.onStatus(listener)
  }

  start(): void {
    this.socket.start()
    if (!this.periodic) {
      this.periodic = setInterval(() => {
        if (this.socket.status === 'online')
          void this.store.requestSync('full').catch(() => undefined)
      }, this.periodicSyncMs)
    }
  }

  stop(): void {
    if (this.periodic) clearInterval(this.periodic)
    this.periodic = null
    this.outbox.stop()
    this.receipts.stop()
    this.uploads.stop()
    this.mediaUrls.clear()
    this.socket.stop()
    for (const off of this.unsubscribe.splice(0)) off()
  }

  /** The user is looking at this conversation: report READ up to what is held (story 3.3). */
  markRead(conversationId: string): Promise<void> {
    return this.receipts.markRead(conversationId)
  }

  /** Queued at once (survives a reload) and sent when the socket is up. */
  send(conversationId: string, body: string) {
    return this.outbox.enqueue(conversationId, body)
  }

  /** Story 4.1: re-encodes, uploads with progress, then queues the IMAGE send. */
  sendImage(conversationId: string, file: Blob) {
    return this.uploads.send(conversationId, file)
  }

  /** Story 4.4: delete one of my messages for everyone; the outcome is for the screen to show. */
  deleteMessage(conversationId: string, seq: number): Promise<DeleteOutcome> {
    return deleteForEveryone({ api: this.api, store: this.store }, conversationId, seq)
  }

  /** Story 5.2: group admins only (the server answers 403 otherwise); the stored conversation follows. */
  setSummaryEnabled(conversationId: string, enabled: boolean) {
    return this.conversations.setSummaryEnabled(conversationId, enabled)
  }

  /** Story 5.2: the catch-up summary of what I had not read when I opened the conversation. Never stored. */
  summarise(conversationId: string, afterSeq?: number): Promise<SummaryResult> {
    return this.api.summarise(conversationId, afterSeq)
  }

  private async handle(frame: ServerFrame): Promise<void> {
    switch (frame.type) {
      case 'authenticated':
        // Never waited for: no flag holds the app back (a failure means no flags).
        void this.flags.refresh()
        await this.outbox.flush()
        this.receipts.resendAfterReconnect()
        // A failed sync or refresh must not hold back the receipts (3.3 review).
        await Promise.allSettled([this.store.requestSync('full'), this.conversations.refresh()])
        await this.receipts.flush()
        return
      case 'ack': {
        const entry = await this.outbox.ack(frame.clientMsgId)
        if (entry) {
          await this.store.receive({
            conversationId: entry.conversationId,
            seq: frame.seq,
            senderId: this.me,
            clientMsgId: entry.clientMsgId,
            type: entry.media ? 'IMAGE' : 'TEXT',
            body: entry.media ? null : entry.body,
            unreadable: false,
            ts: frame.serverTs,
            ...(entry.media ? { media: entry.media } : {}),
          })
        }
        return
      }
      case 'error':
        if (frame.clientMsgId) await this.outbox.error(frame.clientMsgId, frame.code)
        return
      case 'msg':
        await this.store.receive({
          conversationId: frame.conversationId,
          seq: frame.seq,
          senderId: frame.senderId,
          clientMsgId: frame.clientMsgId,
          type: frame.messageType,
          // An IMAGE or a DELETE event (story 4.4) has an empty body: nothing to keep.
          body: frame.media || frame.messageType === 'DELETE' ? null : frame.body,
          unreadable: false,
          ts: frame.serverTs,
          ...(frame.media ? { media: frame.media } : {}),
          ...(frame.targetSeq !== undefined ? { targetSeq: frame.targetSeq } : {}),
        })
        return
      case 'receipt':
        await this.store.applyReceipt(frame.conversationId, frame.userId, frame.upToSeq, frame.kind)
        return
      case 'conversation':
        // Story 7.1: the list has the members and roles, the sync their cursors (the ticks count both). A failure is
        // repaired by the next connect.
        await Promise.allSettled([
          this.conversations.changed(frame.conversationId),
          this.store.requestSync('full'),
        ])
        return
      default:
        // pong and typing: nothing to keep (typing is shown by the chat UI, story 3.3).
        return
    }
  }
}
