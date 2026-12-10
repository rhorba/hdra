import Dexie from 'dexie'
import type { ConversationView } from '../core/api'
import type { HdraDb, OutboxEntry, ReadStateRow, StoredMessage } from '../core/db'
import { conversationTitle, previewOf, unreadCount } from '../core/views'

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
      const last = await range(db, conversation.id, 0).last()
      const unread = await range(db, conversation.id, state?.myLastReadSeq ?? 0).toArray()
      return {
        conversation,
        title: conversationTitle(conversation, me),
        preview: previewOf(last, me),
        unread: unreadCount(unread, state, me),
        activity: last?.ts ?? Date.parse(conversation.updatedAt),
      }
    }),
  )
  return rows.sort((a, b) => b.activity - a.activity || a.title.localeCompare(b.title))
}

export interface ChatData {
  conversation: ConversationView | undefined
  messages: StoredMessage[]
  queued: OutboxEntry[]
  readState: ReadStateRow | undefined
}

/** Everything one open conversation shows. */
export async function chatData(db: HdraDb, conversationId: string): Promise<ChatData> {
  const [conversation, messages, queued, readState] = await Promise.all([
    db.conversations.get(conversationId),
    range(db, conversationId, 0).toArray(),
    db.outbox.filter((e) => e.conversationId === conversationId).toArray(),
    db.readState.get(conversationId),
  ])
  return { conversation, messages, queued, readState }
}
