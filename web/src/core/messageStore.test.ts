import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { HdraDb } from './db'
import { MessageStore } from './messageStore'
import { MAX_CURSORS } from './sync'
import { syncOf, view } from '../test/fakes'

const CHAT = 'aaaaaaaaaaaaaaaaaaaaaaaa'

let db: HdraDb
let n = 0
beforeEach(() => {
  db = new HdraDb(`store-${++n}`)
})
afterEach(async () => {
  await db.delete()
})

describe('MessageStore', () => {
  it('a first sync with no cursors loads every conversation and its read state', async () => {
    const response = syncOf([{ id: CHAT, seqs: [41, 42] }])
    response.conversations[0].readState = {
      myLastReadSeq: 41,
      members: [{ userId: 'amina', lastDeliveredSeq: 42, lastReadSeq: 40 }],
    }
    const sync = vi.fn().mockResolvedValue(response)
    const store = new MessageStore(db, sync, 'youssef')
    const changed: string[] = []
    store.onChange((id) => changed.push(id))

    await store.requestSync()

    expect(sync).toHaveBeenCalledWith({})
    // Joined at 40: the cursor starts at the first message the member may see.
    expect(await store.cursor(CHAT)).toBe(42)
    expect(await store.messages(CHAT)).toEqual([
      {
        conversationId: CHAT,
        seq: 41,
        senderId: 'amina',
        clientMsgId: 'c-41',
        type: 'TEXT',
        body: 'm41',
        unreadable: false,
        ts: 41_000,
      },
      expect.objectContaining({ seq: 42 }),
    ])
    expect(await store.readState(CHAT)).toEqual({
      conversationId: CHAT,
      ...response.conversations[0].readState,
    })
    expect(changed).toEqual([CHAT])
  })

  it('keeps what it has when sync repeats a message, and an unreadable body stays flagged', async () => {
    const response = syncOf([{ id: CHAT, seqs: [1, 2] }])
    response.conversations[0].messages[1] = { ...view(2), body: null, unreadable: true }
    const store = new MessageStore(db, vi.fn().mockResolvedValue(response), 'youssef')
    await store.receive({ ...fromSeq(1), body: 'live copy' })

    await store.requestSync()

    const [one, two] = await store.messages(CHAT)
    expect(one.body).toBe('live copy')
    expect(two).toMatchObject({ body: null, unreadable: true })
  })

  it('keeps the media of an image message from sync (4.1)', async () => {
    const response = syncOf([{ id: CHAT, seqs: [1] }])
    const media = { id: 'm1', mime: 'image/jpeg', size: 1234, w: 800, h: 600 }
    response.conversations[0].messages[0] = { ...view(1), type: 'IMAGE', body: null, media }
    const store = new MessageStore(db, vi.fn().mockResolvedValue(response), 'youssef')

    await store.requestSync()

    expect((await store.messages(CHAT))[0]).toMatchObject({ body: null, media })
  })

  it('sends at most the cursors the server accepts', async () => {
    await db.cursors.bulkPut(
      Array.from({ length: MAX_CURSORS + 5 }, (_, i) => ({ conversationId: `c${i}`, seq: 1 })),
    )
    const sync = vi.fn().mockResolvedValue(syncOf([]))
    await new MessageStore(db, sync, 'me').requestSync()
    expect(Object.keys(sync.mock.calls[0][0])).toHaveLength(MAX_CURSORS)
  })

  it('stops paging after a bounded number of pages', async () => {
    const sync = vi.fn().mockResolvedValue(syncOf([], true))
    await new MessageStore(db, sync, 'me').requestSync()
    expect(sync).toHaveBeenCalledTimes(20)
  })

  it('a full sync asked for while one runs makes exactly one more', async () => {
    let calls = 0
    const sync = vi.fn(async () => {
      calls++
      return syncOf([])
    })
    const store = new MessageStore(db, sync, 'me')
    const first = store.requestSync()
    const second = store.requestSync()
    const third = store.requestSync('gaps')
    await Promise.all([first, second, third])
    expect(calls).toBe(2)
  })

  it('a sync answer never lowers read cursors a live receipt raised while it was in flight', async () => {
    const response = syncOf([{ id: CHAT, seqs: [] }])
    response.conversations[0].readState = {
      myLastReadSeq: 3,
      members: [{ userId: 'amina', lastDeliveredSeq: 8, lastReadSeq: 8 }],
    }
    let release!: () => void
    const gate = new Promise<void>((r) => (release = r))
    const sync = vi.fn(async () => {
      await gate
      return response
    })
    const store = new MessageStore(db, sync, 'youssef')
    await store.applyReceipt(CHAT, 'salma', 4, 'READ') // salma has since left

    const running = store.requestSync()
    await store.applyReceipt(CHAT, 'amina', 10, 'READ')
    await store.applyReceipt(CHAT, 'youssef', 2, 'READ')
    release()
    await running

    expect(await store.readState(CHAT)).toEqual({
      conversationId: CHAT,
      myLastReadSeq: 3,
      members: [{ userId: 'amina', lastDeliveredSeq: 10, lastReadSeq: 10 }],
    })
  })

  describe('receipts', () => {
    it("raise another member's cursors, READ raising delivered too, and never lower them", async () => {
      const store = new MessageStore(db, vi.fn(), 'youssef')
      await store.applyReceipt(CHAT, 'amina', 3, 'DELIVERED')
      await store.applyReceipt(CHAT, 'amina', 5, 'READ')
      await store.applyReceipt(CHAT, 'amina', 4, 'DELIVERED')
      await store.applyReceipt(CHAT, 'salma', 2, 'DELIVERED')

      expect(await store.readState(CHAT)).toEqual({
        conversationId: CHAT,
        myLastReadSeq: null,
        members: [
          { userId: 'amina', lastDeliveredSeq: 5, lastReadSeq: 5 },
          { userId: 'salma', lastDeliveredSeq: 2, lastReadSeq: null },
        ],
      })
    })

    it('from my other device, READ moves my own read cursor; DELIVERED does not matter', async () => {
      const store = new MessageStore(db, vi.fn(), 'youssef')
      await store.applyReceipt(CHAT, 'youssef', 7, 'READ')
      await store.applyReceipt(CHAT, 'youssef', 9, 'DELIVERED')
      await store.applyReceipt(CHAT, 'youssef', 6, 'READ')

      expect(await store.readState(CHAT)).toMatchObject({ myLastReadSeq: 7, members: [] })
    })

    it('a receipt ahead of the messages held is accepted (unordered with msg)', async () => {
      const store = new MessageStore(db, vi.fn(), 'youssef')
      await store.applyReceipt(CHAT, 'amina', 50, 'READ')
      expect(await store.cursor(CHAT)).toBe(0)
      expect((await store.readState(CHAT))?.members[0].lastReadSeq).toBe(50)
    })
  })

  it('stops notifying a listener once unsubscribed', async () => {
    const store = new MessageStore(db, vi.fn(), 'me')
    const listener = vi.fn()
    const off = store.onChange(listener)
    await store.receive(fromSeq(1))
    off()
    await store.receive(fromSeq(2))
    expect(listener).toHaveBeenCalledTimes(1)
  })
})

function fromSeq(seq: number) {
  return {
    conversationId: CHAT,
    seq,
    senderId: 'amina',
    clientMsgId: `c-${seq}`,
    body: `m${seq}`,
    unreadable: false,
    ts: seq,
  }
}
