import { describe, expect, it, vi } from 'vitest'
import { ApiError } from './api'
import type { StoredMessage } from './db'
import { DELETE_WINDOW_MS, MAX_RETRY_AFTER_MS, canDelete, deleteForEveryone } from './deleteMessage'

const ME = 'youssef'
const NOW = 10 * 3_600_000

function mine(overrides: Partial<StoredMessage> = {}): StoredMessage {
  return {
    conversationId: 'c',
    seq: 4,
    senderId: ME,
    clientMsgId: 'x',
    type: 'TEXT',
    body: 'oops',
    unreadable: false,
    ts: NOW - 60_000,
    ...overrides,
  }
}

describe('canDelete (4.4)', () => {
  it('my own TEXT or IMAGE message, not deleted, under an hour old by this device clock', () => {
    expect(canDelete(mine(), ME, NOW)).toBe(true)
    expect(canDelete(mine({ type: 'IMAGE', body: null }), ME, NOW)).toBe(true)
    // Rows stored before 4.4 have no type: content all the same.
    expect(canDelete(mine({ type: undefined }), ME, NOW)).toBe(true)
    expect(canDelete(mine({ ts: NOW - DELETE_WINDOW_MS + 1 }), ME, NOW)).toBe(true)
  })

  it('never for others, deleted ones, events or other types, or at an hour and older', () => {
    expect(canDelete(mine({ senderId: 'amina' }), ME, NOW)).toBe(false)
    expect(canDelete(mine({ deleted: true, body: null }), ME, NOW)).toBe(false)
    expect(canDelete(mine({ type: 'DELETE', targetSeq: 1 }), ME, NOW)).toBe(false)
    expect(canDelete(mine({ type: 'SYSTEM' }), ME, NOW)).toBe(false)
    expect(canDelete(mine({ ts: NOW - DELETE_WINDOW_MS }), ME, NOW)).toBe(false)
  })
})

function setup(...answers: Array<undefined | Error>) {
  const api = { deleteMessage: vi.fn() }
  for (const answer of answers) {
    if (answer) api.deleteMessage.mockRejectedValueOnce(answer)
    else api.deleteMessage.mockResolvedValueOnce(undefined)
  }
  const store = { markDeleted: vi.fn().mockResolvedValue(undefined) }
  const sleep = vi.fn().mockResolvedValue(undefined)
  return { api, store, sleep, run: () => deleteForEveryone({ api, store, sleep }, 'c', 4) }
}

const busy = (status: number, retryAfterMs: number | null = 1_000) =>
  new ApiError(status, null, retryAfterMs)

describe('deleteForEveryone (4.4)', () => {
  it('204 marks the message deleted locally', async () => {
    const { api, store, sleep, run } = setup(undefined)
    expect(await run()).toBe('deleted')
    expect(api.deleteMessage).toHaveBeenCalledWith('c', 4)
    expect(store.markDeleted).toHaveBeenCalledWith('c', 4)
    expect(sleep).not.toHaveBeenCalled()
  })

  it('after a 204, a local failure to mark it still counts as deleted: the event or sync repairs it', async () => {
    const { store, run } = setup(undefined)
    store.markDeleted.mockRejectedValueOnce(new Error('IndexedDB closed'))
    expect(await run()).toBe('deleted')
  })

  it('409 is too late; 403 and 404 are a plain failure; nothing is marked', async () => {
    for (const [status, outcome] of [
      [409, 'too-late'],
      [403, 'failed'],
      [404, 'failed'],
      [401, 'failed'],
    ] as const) {
      const { store, run } = setup(busy(status, null))
      expect(await run()).toBe(outcome)
      expect(store.markDeleted).not.toHaveBeenCalled()
    }
  })

  it('503 or 429 retries once after Retry-After, capped at 5 s, and can then succeed', async () => {
    const { api, store, sleep, run } = setup(busy(503, 30_000), undefined)
    expect(await run()).toBe('deleted')
    expect(sleep).toHaveBeenCalledWith(MAX_RETRY_AFTER_MS)
    expect(api.deleteMessage).toHaveBeenCalledTimes(2)
    expect(store.markDeleted).toHaveBeenCalledTimes(1)

    const second = setup(busy(429, 2_000), busy(409, null))
    expect(await second.run()).toBe('too-late')
    expect(second.sleep).toHaveBeenCalledWith(2_000)
  })

  it('without Retry-After the retry waits 1 s; busy twice asks to try again', async () => {
    const { api, store, sleep, run } = setup(busy(503, null), busy(429))
    expect(await run()).toBe('try-again')
    expect(sleep).toHaveBeenCalledWith(1_000)
    expect(api.deleteMessage).toHaveBeenCalledTimes(2)
    expect(store.markDeleted).not.toHaveBeenCalled()
  })

  it('a network error asks to try again, without an automatic retry', async () => {
    const { api, store, run } = setup(new TypeError('Failed to fetch'))
    expect(await run()).toBe('try-again')
    expect(api.deleteMessage).toHaveBeenCalledTimes(1)
    expect(store.markDeleted).not.toHaveBeenCalled()
  })

  it('the default sleep really waits', async () => {
    vi.useFakeTimers()
    try {
      const api = {
        deleteMessage: vi
          .fn()
          .mockRejectedValueOnce(busy(503, 10))
          .mockResolvedValueOnce(undefined),
      }
      const store = { markDeleted: vi.fn().mockResolvedValue(undefined) }
      const done = deleteForEveryone({ api, store }, 'c', 4)
      await vi.advanceTimersByTimeAsync(10)
      expect(await done).toBe('deleted')
    } finally {
      vi.useRealTimers()
    }
  })
})
