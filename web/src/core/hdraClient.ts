import type { Auth } from './auth'
import { ChatSocket, type SocketStatus } from './chatSocket'
import type { ClientConfig } from './config'
import { HdraDb, deviceId } from './db'
import { MessageStore } from './messageStore'
import { OutboxQueue } from './outbox'
import type { ServerFrame } from './protocol'
import { httpSync, type SyncFetch } from './sync'

/** Periodic sync while connected (system design §failure modes: repairs a lost live push even without a new message). */
export const PERIODIC_SYNC_MS = 60_000

export interface ClientParts {
  me: string
  socket: ChatSocket
  outbox: OutboxQueue
  store: MessageStore
  periodicSyncMs?: number
}

/**
 * Story 3.2: wires the socket, the outbox and the store for one signed-in user. On every authenticated connect it
 * resends what is pending and syncs; acks and live messages go to the store, which repairs gaps by itself.
 */
export class HdraClient {
  readonly me: string
  readonly store: MessageStore
  readonly outbox: OutboxQueue
  private readonly socket: ChatSocket
  private readonly periodicSyncMs: number
  private periodic: ReturnType<typeof setInterval> | null = null
  private readonly unsubscribe: Array<() => void> = []

  constructor(parts: ClientParts) {
    this.me = parts.me
    this.socket = parts.socket
    this.outbox = parts.outbox
    this.store = parts.store
    this.periodicSyncMs = parts.periodicSyncMs ?? PERIODIC_SYNC_MS
    this.unsubscribe.push(
      this.socket.onFrame((frame) => void this.handle(frame).catch(() => undefined)),
    )
  }

  static async open(auth: Auth, config: ClientConfig, me: string, fetchSync?: SyncFetch) {
    const db = new HdraDb(me)
    const socket = new ChatSocket({ url: config.wsUrl, tokens: auth, deviceId: await deviceId(db) })
    const outbox = new OutboxQueue(db, (frame) => socket.send(frame))
    const store = new MessageStore(db, fetchSync ?? httpSync(config.apiUrl, auth), me)
    return new HdraClient({ me, socket, outbox, store })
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
    this.socket.stop()
    for (const off of this.unsubscribe.splice(0)) off()
  }

  /** Queued at once (survives a reload) and sent when the socket is up. */
  send(conversationId: string, body: string) {
    return this.outbox.enqueue(conversationId, body)
  }

  private async handle(frame: ServerFrame): Promise<void> {
    switch (frame.type) {
      case 'authenticated':
        await this.outbox.flush()
        await this.store.requestSync('full')
        return
      case 'ack': {
        const entry = await this.outbox.ack(frame.clientMsgId)
        if (entry) {
          await this.store.receive({
            conversationId: entry.conversationId,
            seq: frame.seq,
            senderId: this.me,
            clientMsgId: entry.clientMsgId,
            body: entry.body,
            unreadable: false,
            ts: frame.serverTs,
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
          body: frame.body,
          unreadable: false,
          ts: frame.serverTs,
        })
        return
      case 'receipt':
        await this.store.applyReceipt(frame.conversationId, frame.userId, frame.upToSeq, frame.kind)
        return
      default:
        // pong and typing: nothing to keep (typing is shown by the chat UI, story 3.3).
        return
    }
  }
}
