import type { TokenSource } from './auth'
import type { SyncResponse } from './protocol'

/** POST /api/v1/sync (story 3.1): conversation id → the client's cursor. */
export type SyncFetch = (cursors: Record<string, number>) => Promise<SyncResponse>

/** The server accepts at most this many cursors (SyncService.MAX_CONVERSATIONS). */
export const MAX_CURSORS = 1_000

export function httpSync(
  apiUrl: string,
  tokens: TokenSource,
  fetchImpl: typeof fetch = (...args) => fetch(...args),
): SyncFetch {
  return async (cursors) => {
    const token = await tokens.getAccessToken()
    if (!token) throw new Error('Signed out')
    const response = await fetchImpl(`${apiUrl}/api/v1/sync`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify({ cursors }),
    })
    if (!response.ok) throw new Error(`Sync failed: ${response.status}`)
    return (await response.json()) as SyncResponse
  }
}
