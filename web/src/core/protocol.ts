/**
 * The wire contract, copied from system design §protocol and §REST: JSON frames on /ws with `type` as the
 * discriminator, and the POST /api/v1/sync shapes.
 */

export type ReceiptKind = 'DELIVERED' | 'READ'

/** Story 4.1: the image a message points at, as the server stored it (`w`/`h` are the uploaded pixels). */
export interface MediaRef {
  id: string
  mime: string
  size: number
  w: number
  h: number
}

export type ClientFrame =
  | { type: 'auth'; accessToken: string; deviceId: string }
  | { type: 'ping' }
  | { type: 'send'; clientMsgId: string; conversationId: string; messageType: 'TEXT'; body: string }
  | {
      type: 'send'
      clientMsgId: string
      conversationId: string
      messageType: 'IMAGE'
      mediaId: string
      w: number
      h: number
    }
  | { type: 'receipt'; conversationId: string; upToSeq: number; kind: ReceiptKind }
  | { type: 'typing'; conversationId: string }

export type ErrorCode =
  | 'NOT_MEMBER'
  | 'RATE_LIMITED'
  | 'UNAVAILABLE'
  | 'MALFORMED'
  | 'UNKNOWN_TYPE'
  | 'INVALID'
  | 'ALREADY_AUTHENTICATED'

export interface MsgFrame {
  type: 'msg'
  conversationId: string
  seq: number
  senderId: string
  clientMsgId: string
  messageType: string
  body: string
  serverTs: number
  /** IMAGE only (story 4.1). */
  media?: MediaRef
  /** DELETE only (story 4.4): the seq deleted; the body is empty. */
  targetSeq?: number
}

export type ServerFrame =
  | { type: 'authenticated'; userId: string }
  | { type: 'pong' }
  | { type: 'ack'; clientMsgId: string; seq: number; serverTs: number }
  | { type: 'error'; clientMsgId?: string; code: ErrorCode }
  | MsgFrame
  | { type: 'receipt'; conversationId: string; userId: string; upToSeq: number; kind: ReceiptKind }
  | { type: 'typing'; conversationId: string; userId: string }
  /** Story 7.1: a group I am or was in changed; what changed is read over REST. */
  | { type: 'conversation'; conversationId: string }

const SERVER_TYPES = new Set([
  'authenticated',
  'pong',
  'ack',
  'error',
  'msg',
  'receipt',
  'typing',
  'conversation',
])

/** Null for anything that is not a JSON object with a known `type`; the socket drops it. */
export function parseServerFrame(data: unknown): ServerFrame | null {
  if (typeof data !== 'string') return null
  try {
    const frame: unknown = JSON.parse(data)
    if (typeof frame === 'object' && frame !== null && 'type' in frame) {
      const type = (frame as { type: unknown }).type
      if (typeof type === 'string' && SERVER_TYPES.has(type)) return frame as ServerFrame
    }
  } catch {
    // not JSON
  }
  return null
}

/** Close codes (story 1.3). */
export const CloseCode = {
  /** No or invalid auth, a frame before auth, or token expiry: reconnect with a fresh token. */
  UNAUTHENTICATED: 4401,
  /** A newer socket from the same device took over: do not fight it. */
  REPLACED: 4409,
  /** Story 4.3: the user already has the maximum of live devices: retry slowly, another may close. */
  TOO_MANY_CONNECTIONS: 4429,
  /** Tokens cannot be verified right now: retry with backoff. */
  TRY_LATER: 4503,
} as const

// ---- REST: POST /api/v1/sync (story 3.1) ----

export interface MessageView {
  seq: number
  senderId: string
  clientMsgId: string | null
  type: string
  body: string | null
  unreadable: boolean
  /** ISO instant */
  createdAt: string
  /** IMAGE only (story 4.1). */
  media?: MediaRef
  /** DELETE only (story 4.4): the seq deleted. */
  targetSeq?: number
  /** Story 4.4: a tombstone (original type, no body, no media); always present. */
  deleted: boolean
}

export interface MemberCursor {
  userId: string
  lastDeliveredSeq: number | null
  lastReadSeq: number | null
}

export interface ReadState {
  myLastReadSeq: number | null
  members: MemberCursor[]
}

export interface ConversationSync {
  conversationId: string
  lastSeq: number
  messages: MessageView[]
  hasMore: boolean
  readState: ReadState
}

export interface SyncResponse {
  conversations: ConversationSync[]
  hasMore: boolean
}
