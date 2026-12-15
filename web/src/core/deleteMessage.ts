import { ApiError, type HdraApi } from './api'
import { isDeleteEvent, type StoredMessage } from './db'
import type { MessageStore } from './messageStore'

/** Story 4.4: a sender may delete for everyone up to an hour after the message was stored (the server judges). */
export const DELETE_WINDOW_MS = 3_600_000

/** A Retry-After longer than this is not waited for: the user is looking at a pending button. */
export const MAX_RETRY_AFTER_MS = 5_000

/** Used when a 503 or 429 comes without a usable Retry-After. */
const DEFAULT_RETRY_AFTER_MS = 1_000

/**
 * What the user is told: `deleted` (204), `too-late` (409: too old or no longer deletable), `failed` (403, 404 or
 * anything else the server refused), `try-again` (still busy after one retry, or the network failed).
 */
export type DeleteOutcome = 'deleted' | 'too-late' | 'failed' | 'try-again'

/**
 * Whether to offer "Delete for everyone": my own TEXT or IMAGE message, not already deleted, younger than an hour by
 * this device's clock. Rows from before 4.4 have no type and are content.
 */
export function canDelete(message: StoredMessage, me: string, now: number): boolean {
  if (message.senderId !== me || message.deleted || isDeleteEvent(message)) return false
  const type = message.type ?? 'TEXT'
  if (type !== 'TEXT' && type !== 'IMAGE') return false
  return now - message.ts < DELETE_WINDOW_MS
}

export interface DeleteDeps {
  api: Pick<HdraApi, 'deleteMessage'>
  store: Pick<MessageStore, 'markDeleted'>
  sleep?: (ms: number) => Promise<void>
}

const realSleep = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms))

/**
 * Asks the server to delete one of my messages. Not optimistic: only a 204 marks it deleted here (the DELETE event that
 * follows on every device does the same). A busy server (503, 429) gets one retry after its Retry-After.
 */
export async function deleteForEveryone(
  deps: DeleteDeps,
  conversationId: string,
  seq: number,
): Promise<DeleteOutcome> {
  const sleep = deps.sleep ?? realSleep
  for (let attempt = 0; ; attempt++) {
    try {
      await deps.api.deleteMessage(conversationId, seq)
    } catch (error) {
      if (!(error instanceof ApiError)) return 'try-again'
      if (error.status === 409) return 'too-late'
      if (error.status !== 503 && error.status !== 429) return 'failed'
      if (attempt > 0) return 'try-again'
      await sleep(Math.min(error.retryAfterMs ?? DEFAULT_RETRY_AFTER_MS, MAX_RETRY_AFTER_MS))
      continue
    }
    // The server has deleted it: a local failure here is repaired by the DELETE event or the next sync.
    await deps.store.markDeleted(conversationId, seq).catch(() => undefined)
    return 'deleted'
  }
}
