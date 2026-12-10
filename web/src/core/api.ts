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

/** A non-2xx answer; `detail` is the RFC 9457 problem detail when the server sent one. */
export class ApiError extends Error {
  readonly status: number
  readonly detail: string | null

  constructor(status: number, detail: string | null) {
    super(detail ?? `Request failed: ${status}`)
    this.status = status
    this.detail = detail
  }
}

export interface HdraApi {
  conversations(): Promise<ConversationView[]>
  startDirect(peerId: string): Promise<ConversationView>
  searchUsers(q: string, signal?: AbortSignal): Promise<UserSummary[]>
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
      throw new ApiError(response.status, detail)
    }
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
  }
}
