import type { ConversationView } from './api'
import { isDeleteEvent, type OutboxEntry, type ReadStateRow, type StoredMessage } from './db'
import type { Upload } from './mediaUpload'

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
  // The conversation's members plus anyone the read state knows: after a sync it follows the server's membership,
  // so a member added elsewhere counts before the conversation table catches up (3.3 review).
  const cursors = new Map((readState?.members ?? []).map((m) => [m.userId, m]))
  const others = new Set([...(conversation?.members ?? []).map((m) => m.userId), ...cursors.keys()])
  others.delete(me)
  if (others.size === 0) return 'sent'
  const reached = (field: 'lastDeliveredSeq' | 'lastReadSeq') =>
    [...others].every((userId) => (cursors.get(userId)?.[field] ?? 0) >= seq)
  if (reached('lastReadSeq')) return 'read'
  if (reached('lastDeliveredSeq')) return 'delivered'
  return 'sent'
}

/**
 * Messages from others above my read cursor (UX principle: unread comes from cursors, the same on every device).
 * Story 4.4: DELETE events and tombstones never count.
 */
export function isUnread(
  message: StoredMessage,
  myLastReadSeq: number | null | undefined,
  me: string,
): boolean {
  if (message.deleted || isDeleteEvent(message)) return false
  return message.senderId !== me && message.seq > (myLastReadSeq ?? 0)
}

/** Story 4.4: what a tombstone shows, in the list and in the chat. */
export const DELETED_TEXT = 'This message was deleted'

/** The other member's name for a DIRECT conversation, the title for a group. */
export function conversationTitle(conversation: ConversationView, me: string): string {
  if (conversation.type === 'GROUP') return conversation.title ?? 'Group'
  return conversation.members.find((m) => m.userId !== me)?.name ?? 'Just you'
}

export function nameOf(conversation: ConversationView | undefined, userId: string): string {
  return conversation?.members.find((m) => m.userId === userId)?.name ?? userId
}

/** One line for the list: the newest message (never a DELETE event, see queries), mine prefixed. */
export function previewOf(message: StoredMessage | undefined, me: string): string {
  if (!message) return ''
  if (message.deleted) return DELETED_TEXT
  const text = message.unreadable
    ? 'Message unavailable'
    : message.media
      ? 'Photo'
      : (message.body ?? '')
  return message.senderId === me ? `You: ${text}` : text
}

/**
 * A row of the message list: stored messages by seq, then my queued sends and photos still uploading, by when I wrote
 * them. An upload and the queued send it becomes share a key, so the bubble stays in place when the outbox takes over.
 */
export type ChatItem =
  | { kind: 'stored'; key: string; message: StoredMessage; mine: boolean }
  | { kind: 'queued'; key: string; entry: OutboxEntry }
  | { kind: 'upload'; key: string; upload: Upload }

export function chatItems(
  messages: StoredMessage[],
  queued: OutboxEntry[],
  me: string,
  uploads: Upload[] = [],
): ChatItem[] {
  const stored = messages
    .filter((message) => !isDeleteEvent(message))
    .sort((a, b) => a.seq - b.seq)
    .map<ChatItem>((message) => ({
      kind: 'stored',
      // Mine keeps the key its queued row had, so the bubble (and an open photo viewer) survives the ack.
      key:
        message.senderId === me && message.clientMsgId !== null
          ? `q${message.clientMsgId}`
          : `s${message.seq}`,
      message,
      mine: message.senderId === me,
    }))
  // An upload already queued or stored shows as that message instead.
  const taken = new Set([
    ...queued.map((e) => e.clientMsgId),
    ...messages.map((m) => m.clientMsgId).filter((id) => id !== null),
  ])
  const pending = [
    ...queued.map((entry) => ({
      at: entry.createdAt,
      item: { kind: 'queued', key: `q${entry.clientMsgId}`, entry } as ChatItem,
    })),
    ...uploads
      .filter((upload) => !taken.has(upload.id))
      .map((upload) => ({
        at: upload.createdAt,
        item: { kind: 'upload', key: `q${upload.id}`, upload } as ChatItem,
      })),
  ]
    .sort((a, b) => a.at - b.at)
    .map((p) => p.item)
  return [...stored, ...pending]
}

/** UI doc: bubbles are at most 80% wide; a photo is also capped so a tall one does not fill the screen. */
const MAX_W = 240
const MAX_H = 320

/** The box a w × h photo is shown in: known before it loads, so the list never jumps (story 4.1). */
export function displaySize(w: number, h: number): { width: number; height: number } {
  const scale = Math.min(1, MAX_W / w, MAX_H / h)
  return { width: Math.max(1, Math.round(w * scale)), height: Math.max(1, Math.round(h * scale)) }
}

/** UX journey 5: the catch-up pill shows from this many unread on. */
export const CATCH_UP_ABOVE = 30

/**
 * Story 5.2: others' messages after the read cursor I had when I opened the conversation. Counted live, so messages a
 * sync brings after the open still count, and marking the chat read does not lower it.
 */
export function unreadSince(messages: StoredMessage[], readSeq: number, me: string): number {
  return messages.filter((m) => isUnread(m, readSeq, me)).length
}

/** Story 5.2: a group opted in, the flag on for me, and more than {@link CATCH_UP_ABOVE} unread when I opened it. */
export function offersCatchUp(
  conversation: ConversationView | undefined,
  flagOn: boolean,
  unreadAtOpen: number,
): boolean {
  return (
    conversation?.type === 'GROUP' &&
    conversation.summaryEnabled === true &&
    flagOn &&
    unreadAtOpen > CATCH_UP_ABOVE
  )
}
