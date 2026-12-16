import type { TokenSource } from './auth'

/** System design §REST: a member of a conversation, with the directory's display name (story 3.3). */
export interface MemberView {
  userId: string
  role: 'ADMIN' | 'MEMBER'
  name: string
}

export interface ConversationView {
  id: string
  type: 'DIRECT' | 'GROUP'
  title: string | null
  members: MemberView[]
  lastSeq: number
  /** ISO instant */
  updatedAt: string
}

/** Story 3.0 directory search result: never an email. */
export interface UserSummary {
  id: string
  name: string
}

/** GET /api/v1/conversations returns at most this many (ConversationController). */
export const MAX_CONVERSATIONS = 100

/**
 * A non-2xx answer; `detail` is the RFC 9457 problem detail when the server sent one, `retryAfterMs` the Retry-After
 * header when it is a number of seconds (story 4.4).
 */
export class ApiError extends Error {
  readonly status: number
  readonly detail: string | null
  readonly retryAfterMs: number | null

  constructor(status: number, detail: string | null, retryAfterMs: number | null = null) {
    super(detail ?? `Request failed: ${status}`)
    this.status = status
    this.detail = detail
    this.retryAfterMs = retryAfterMs
  }
}

function retryAfterMs(response: Response): number | null {
  const value = response.headers.get('Retry-After')
  return value !== null && /^\d+$/.test(value.trim()) ? Number(value) * 1_000 : null
}

/**
 * Story 4.1: where to PUT one image. The URL is a bearer credential: never logged, never stored. `headers` must be sent
 * as given (they are signed); `expiresAt` is epoch ms.
 */
export interface UploadTarget {
  mediaId: string
  uploadUrl: string
  method: string
  headers: Record<string, string>
  expiresAt: number
}

/** Story 4.1: a short-lived GET URL for an image; `expiresAt` is epoch ms. */
export interface MediaUrl {
  url: string
  expiresAt: number
}

/** `thumb` falls back to the full image on the server while the thumbnail is not made yet. */
export type MediaVariant = 'full' | 'thumb'

export interface HdraApi {
  conversations(): Promise<ConversationView[]>
  startDirect(peerId: string): Promise<ConversationView>
  searchUsers(q: string, signal?: AbortSignal): Promise<UserSummary[]>
  presign(conversationId: string, mime: string, size: number): Promise<UploadTarget>
  mediaUrl(conversationId: string, mediaId: string, variant: MediaVariant): Promise<MediaUrl>
  /** Story 4.4: delete my message for everyone; resolves on 204 (also when it was already deleted). */
  deleteMessage(conversationId: string, seq: number): Promise<void>
}

export function restApi(
  apiUrl: string,
  tokens: TokenSource,
  fetchImpl: typeof fetch = (...args) => fetch(...args),
): HdraApi {
  async function call<T>(path: string, init: RequestInit = {}): Promise<T> {
    const token = await tokens.getAccessToken()
    if (!token) throw new ApiError(401, 'Signed out')
    const response = await fetchImpl(`${apiUrl}${path}`, {
      ...init,
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
    })
    if (!response.ok) {
      let detail: string | null = null
      try {
        detail = ((await response.json()) as { detail?: string }).detail ?? null
      } catch {
        // not a problem document
      }
      throw new ApiError(response.status, detail, retryAfterMs(response))
    }
    if (response.status === 204) return undefined as T
    return (await response.json()) as T
  }

  return {
    conversations: () => call(`/api/v1/conversations?limit=${MAX_CONVERSATIONS}`),
    startDirect: (peerId) =>
      call('/api/v1/conversations', {
        method: 'POST',
        body: JSON.stringify({ type: 'DIRECT', peerId }),
      }),
    searchUsers: async (q, signal) =>
      (
        await call<{ users: UserSummary[] }>(`/api/v1/users?q=${encodeURIComponent(q)}`, {
          signal,
        })
      ).users,
    presign: (conversationId, mime, size) =>
      call('/api/v1/media/presign', {
        method: 'POST',
        body: JSON.stringify({ conversationId, mime, size }),
      }),
    mediaUrl: (conversationId, mediaId, variant) =>
      call(
        `/api/v1/media/${encodeURIComponent(conversationId)}/${encodeURIComponent(mediaId)}?variant=${variant}`,
      ),
    deleteMessage: (conversationId, seq) =>
      call(`/api/v1/conversations/${encodeURIComponent(conversationId)}/messages/${seq}`, {
        method: 'DELETE',
      }),
  }
}
