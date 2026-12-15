import Dexie, { type Table } from 'dexie'
import type { ConversationView } from './api'
import type { MediaRef, MemberCursor } from './protocol'

/** One message as the client keeps it, whether it came live, from an ack or from sync. */
export interface StoredMessage {
  conversationId: string
  seq: number
  senderId: string
  clientMsgId: string | null
  /**
   * The server's message type: TEXT, IMAGE or, story 4.4, DELETE. Rows stored before 4.4 have none and are TEXT, or
   * IMAGE when they carry media.
   */
  type?: string
  body: string | null
  unreadable: boolean
  /** epoch ms */
  ts: number
  /** Story 4.1: set on IMAGE messages; never a URL (those are short-lived credentials, fetched when shown). */
  media?: MediaRef
  /** Story 4.4: deleted for everyone; body and media are gone. */
  deleted?: boolean
  /**
   * Story 4.4, DELETE events only: the seq they deleted. The event is kept, never shown, so its seq counts toward the
   * cursor and a target that arrives after it is still stored deleted.
   */
  targetSeq?: number
}

/** Story 4.4: a DELETE event is stored for the cursor and for ordering, never shown or counted. */
export function isDeleteEvent(message: StoredMessage): boolean {
  return message.type === 'DELETE'
}

/** A send waiting for its ack (ADR-5): retried with the same clientMsgId until acked or refused. */
export interface OutboxEntry {
  clientMsgId: string
  conversationId: string
  /** Empty for an image. */
  body: string
  /** Story 4.1: an uploaded image; the outbox resends only the frame, the bytes are already stored. */
  media?: MediaRef
  createdAt: number
  state: 'pending' | 'failed'
  error?: string
}

/**
 * The sync cursor: the highest seq held with nothing missing below it, or below which sync has confirmed the gaps
 * are legal (system design §sync, cursor rule).
 */
export interface CursorRow {
  conversationId: string
  seq: number
}

export interface ReadStateRow {
  conversationId: string
  myLastReadSeq: number | null
  members: MemberCursor[]
}

export interface MetaRow {
  key: string
  value: string
}

/** One database per signed-in user, so a second account on the same browser never sees the first one's messages. */
export class HdraDb extends Dexie {
  messages!: Table<StoredMessage, [string, number]>
  outbox!: Table<OutboxEntry, string>
  cursors!: Table<CursorRow, string>
  readState!: Table<ReadStateRow, string>
  meta!: Table<MetaRow, string>
  /** Story 3.3: the conversations as GET /conversations last returned them (titles, members, names). */
  conversations!: Table<ConversationView, string>

  constructor(userId: string) {
    super(`hdra-${userId}`)
    this.version(1).stores({
      messages: '[conversationId+seq], conversationId',
      outbox: 'clientMsgId, createdAt',
      cursors: 'conversationId',
      readState: 'conversationId',
      meta: 'key',
    })
    this.version(2).stores({ conversations: 'id' })
    // Story 4.4: find the DELETE event for a seq. Rows without targetSeq (everything but events) are not indexed, so
    // existing data needs no upgrade.
    this.version(3).stores({
      messages: '[conversationId+seq], conversationId, [conversationId+targetSeq]',
    })
  }
}

/** This browser's device id for the user (auth frame, `[A-Za-z0-9_-]{1,64}`), created once. */
export async function deviceId(db: HdraDb, newId: () => string = () => crypto.randomUUID()) {
  return db.transaction('rw', db.meta, async () => {
    const row = await db.meta.get('deviceId')
    if (row) return row.value
    const id = newId()
    await db.meta.put({ key: 'deviceId', value: id })
    return id
  })
}
