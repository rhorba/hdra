import type { ConversationView } from './api'
import type { OutboxEntry, ReadStateRow, StoredMessage } from './db'

/** UX journey 2: clock, ✓, ✓✓, blue ✓✓; a send the server refused is `failed`. */
export type Tick = 'pending' | 'failed' | 'sent' | 'delivered' | 'read'

/** A stored message has been acked, so it is past pending and cannot have failed. */
export type StoredTick = Exclude<Tick, 'pending' | 'failed'>

/** What the screen reader says for each tick (UI doc §accessibility). */
export const TICK_LABEL: Record<Tick, string> = {
  pending: 'Sending',
  failed: 'Not sent',
  sent: 'Sent',
  delivered: 'Delivered',
  read: 'Read',
}

/**
 * The tick of one of my stored (acked) messages: delivered once every other member has it, read once every other
 * member has read it. Members come from the conversation; one the read state does not mention has neither.
 */
export function tickOf(
  seq: number,
  conversation: ConversationView | undefined,
  readState: ReadStateRow | undefined,
  me: string,
): StoredTick {
  const others = (conversation?.members ?? []).filter((m) => m.userId !== me)
  if (others.length === 0) return 'sent'
  const cursors = new Map((readState?.members ?? []).map((m) => [m.userId, m]))
  const reached = (field: 'lastDeliveredSeq' | 'lastReadSeq') =>
    others.every((m) => (cursors.get(m.userId)?.[field] ?? 0) >= seq)
  if (reached('lastReadSeq')) return 'read'
  if (reached('lastDeliveredSeq')) return 'delivered'
  return 'sent'
}

/** Messages from others above my read cursor (UX principle: unread comes from cursors, the same on every device). */
export function unreadCount(
  messages: StoredMessage[],
  readState: ReadStateRow | undefined,
  me: string,
): number {
  const read = readState?.myLastReadSeq ?? 0
  return messages.filter((m) => m.senderId !== me && m.seq > read).length
}

/** The other member's name for a DIRECT conversation, the title for a group. */
export function conversationTitle(conversation: ConversationView, me: string): string {
  if (conversation.type === 'GROUP') return conversation.title ?? 'Group'
  return conversation.members.find((m) => m.userId !== me)?.name ?? 'Just you'
}

export function nameOf(conversation: ConversationView | undefined, userId: string): string {
  return conversation?.members.find((m) => m.userId === userId)?.name ?? userId
}

/** One line for the list: the newest message, mine prefixed. */
export function previewOf(message: StoredMessage | undefined, me: string): string {
  if (!message) return ''
  const text = message.unreadable ? 'Message unavailable' : (message.body ?? '')
  return message.senderId === me ? `You: ${text}` : text
}

/** A row of the message list: stored messages by seq, then my queued sends by when I wrote them. */
export type ChatItem =
  | { kind: 'stored'; key: string; message: StoredMessage; mine: boolean }
  | { kind: 'queued'; key: string; entry: OutboxEntry }

export function chatItems(
  messages: StoredMessage[],
  queued: OutboxEntry[],
  me: string,
): ChatItem[] {
  const stored = [...messages]
    .sort((a, b) => a.seq - b.seq)
    .map<ChatItem>((message) => ({
      kind: 'stored',
      key: `s${message.seq}`,
      message,
      mine: message.senderId === me,
    }))
  const pending = [...queued]
    .sort((a, b) => a.createdAt - b.createdAt)
    .map<ChatItem>((entry) => ({ kind: 'queued', key: `q${entry.clientMsgId}`, entry }))
  return [...stored, ...pending]
}
