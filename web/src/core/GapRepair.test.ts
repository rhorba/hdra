import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { HdraDb, type StoredMessage } from './db'
import { MessageStore } from './messageStore'
import type { SyncResponse } from './protocol'
import { deferred, syncOf } from '../test/fakes'

const CHAT = 'aaaaaaaaaaaaaaaaaaaaaaaa'
const OTHER = 'bbbbbbbbbbbbbbbbbbbbbbbb'

function live(seq: number, conversationId = CHAT): StoredMessage {
  return {
    conversationId,
    seq,
    senderId: 'amina',
    clientMsgId: `c-${seq}`,
    body: `m${seq}`,
    unreadable: false,
    ts: seq,
  }
}

let db: HdraDb
let n = 0
beforeEach(() => {
  db = new HdraDb(`gap-${++n}`)
})
afterEach(async () => {
  await db.delete()
})

async function upTo(store: MessageStore, last: number, conversationId = CHAT) {
  for (let seq = 1; seq <= last; seq++) await store.receive(live(seq, conversationId))
}

/** Release gate 5 (test strategy): receiving seq 7 after 5 triggers sync for that conversation exactly once. */
describe('GapRepairTest', () => {
  it('seq 7 after 5 triggers exactly one sync, from cursor 5, which fills 6', async () => {
    const sync = vi.fn().mockResolvedValue(syncOf([{ id: CHAT, seqs: [6, 7] }]))
    const store = new MessageStore(db, sync, 'youssef')
    await upTo(store, 5)
    expect(sync).not.toHaveBeenCalled()

    await store.receive(live(7))

    expect(sync).toHaveBeenCalledTimes(1)
    expect(sync).toHaveBeenCalledWith({ [CHAT]: 5 })
    expect((await store.messages(CHAT)).map((m) => m.seq)).toEqual([1, 2, 3, 4, 5, 6, 7])
    expect(await store.cursor(CHAT)).toBe(7)
  })

  it('in-order messages and repeats never sync', async () => {
    const sync = vi.fn()
    const store = new MessageStore(db, sync, 'youssef')
    await upTo(store, 3)
    await store.receive(live(2))
    await store.receive(live(3))

    expect(sync).not.toHaveBeenCalled()
    expect(await store.cursor(CHAT)).toBe(3)
    expect(await store.messages(CHAT)).toHaveLength(3)
  })

  it('further gaps while that sync is in flight fold into it when it fills them: still one call', async () => {
    const pending = deferred<SyncResponse>()
    const sync = vi.fn().mockReturnValue(pending.promise)
    const store = new MessageStore(db, sync, 'youssef')
    await upTo(store, 5)

    const first = store.receive(live(7))
    await vi.waitFor(() => expect(sync).toHaveBeenCalledTimes(1))
    const second = store.receive(live(8))
    const third = store.receive(live(7))
    pending.resolve(syncOf([{ id: CHAT, seqs: [6, 7, 8] }]))
    await Promise.all([first, second, third])

    expect(sync).toHaveBeenCalledTimes(1)
    expect(await store.cursor(CHAT)).toBe(8)
  })

  it('a gap the in-flight sync did not fill gets exactly one follow-up', async () => {
    const pending = deferred<SyncResponse>()
    const sync = vi
      .fn()
      .mockReturnValueOnce(pending.promise)
      .mockResolvedValueOnce(syncOf([{ id: OTHER, seqs: [1, 2, 3] }]))
    const store = new MessageStore(db, sync, 'youssef')
    await upTo(store, 5)

    const first = store.receive(live(7))
    await vi.waitFor(() => expect(sync).toHaveBeenCalledTimes(1))
    // A gap in another conversation, seen after the first request left.
    const other = store.receive(live(3, OTHER))
    const again = store.receive(live(4, OTHER))
    pending.resolve(syncOf([{ id: CHAT, seqs: [6, 7] }]))
    await Promise.all([first, other, again])

    expect(sync).toHaveBeenCalledTimes(2)
    expect(sync).toHaveBeenLastCalledWith({ [CHAT]: 7 })
    expect(await store.cursor(OTHER)).toBe(4)
  })

  it('a seq the server does not have is a legal gap: the cursor moves past it and no sync repeats', async () => {
    const sync = vi.fn().mockResolvedValue(syncOf([{ id: CHAT, seqs: [7] }]))
    const store = new MessageStore(db, sync, 'youssef')
    await upTo(store, 5)

    await store.receive(live(7))
    await store.receive(live(8))

    expect(sync).toHaveBeenCalledTimes(1)
    expect(await store.cursor(CHAT)).toBe(8)
    expect((await store.messages(CHAT)).map((m) => m.seq)).toEqual([1, 2, 3, 4, 5, 7, 8])
  })

  it('a long gap is paged with hasMore until caught up', async () => {
    const first = Array.from({ length: 200 }, (_, i) => i + 6)
    const sync = vi
      .fn()
      .mockResolvedValueOnce(syncOf([{ id: CHAT, seqs: first, hasMore: true }], true))
      .mockResolvedValueOnce(syncOf([{ id: CHAT, seqs: [206, 207] }]))
    const store = new MessageStore(db, sync, 'youssef')
    await upTo(store, 5)

    await store.receive(live(207))

    expect(sync).toHaveBeenNthCalledWith(1, { [CHAT]: 5 })
    expect(sync).toHaveBeenNthCalledWith(2, { [CHAT]: 205 })
    expect(await store.cursor(CHAT)).toBe(207)
    expect(await store.messages(CHAT)).toHaveLength(207)
  })

  it('a failed sync leaves the gap in place, and the next trigger tries again', async () => {
    const sync = vi
      .fn()
      .mockRejectedValueOnce(new Error('503'))
      .mockResolvedValueOnce(syncOf([{ id: CHAT, seqs: [6, 7] }]))
    const store = new MessageStore(db, sync, 'youssef')
    await upTo(store, 5)

    await expect(store.receive(live(7))).rejects.toThrow('503')
    expect(await store.cursor(CHAT)).toBe(5)

    await store.requestSync()
    expect(await store.cursor(CHAT)).toBe(7)
  })
})
