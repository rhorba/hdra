import Dexie from 'dexie'
import type { ConversationView } from '../core/api'
import {
  isDeleteEvent,
  type HdraDb,
  type OutboxEntry,
  type ReadStateRow,
  type StoredMessage,
} from '../core/db'
import { conversationTitle, isUnread, previewOf } from '../core/views'

export interface ConversationSummary {
  conversation: ConversationView
  title: string
  preview: string
  unread: number
  /** epoch ms of the newest message, else when the conversation last changed */
  activity: number
}

function range(db: HdraDb, conversationId: string, fromSeq: number) {
  return db.messages
    .where('[conversationId+seq]')
    .between([conversationId, fromSeq], [conversationId, Dexie.maxKey], false, true)
}

/** The conversation list: newest activity first. */
export async function conversationSummaries(
  db: HdraDb,
  me: string,
): Promise<ConversationSummary[]> {
  const conversations = await db.conversations.toArray()
  const rows = await Promise.all(
    conversations.map(async (conversation) => {
      const state = await db.readState.get(conversation.id)
      // Story 4.4: a DELETE event is never the newest message shown; its tombstone may be.
      const last = await range(db, conversation.id, 0)
        .reverse()
        .filter((m) => !isDeleteEvent(m))
        .first()
      // Counted, not loaded: a never-read conversation can hold its whole history (3.3 review).
      const unread = await range(db, conversation.id, state?.myLastReadSeq ?? 0)
        .filter((m) => isUnread(m, state?.myLastReadSeq, me))
        .count()
      return {
        conversation,
        title: conversationTitle(conversation, me),
        preview: previewOf(last, me),
        unread,
        activity: last?.ts ?? Date.parse(conversation.updatedAt),
      }
    }),
  )
  return rows.sort((a, b) => b.activity - a.activity || a.title.localeCompare(b.title))
}

export interface ChatData {
  conversation: ConversationView | undefined
  /** The store's gap-free cursor: how far READ can go. */
  cursor: number
  messages: StoredMessage[]
  queued: OutboxEntry[]
  readState: ReadStateRow | undefined
}

/** Everything one open conversation shows. */
export async function chatData(db: HdraDb, conversationId: string): Promise<ChatData> {
  const [conversation, cursor, messages, queued, readState] = await Promise.all([
    db.conversations.get(conversationId),
    db.cursors.get(conversationId).then((row) => row?.seq ?? 0),
    range(db, conversationId, 0).toArray(),
    db.outbox.filter((e) => e.conversationId === conversationId).toArray(),
    db.readState.get(conversationId),
  ])
  return { conversation, cursor, messages, queued, readState }
}
