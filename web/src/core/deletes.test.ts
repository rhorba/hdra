import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { HdraDb, type StoredMessage } from './db'
import { MessageStore } from './messageStore'
import type { MessageView } from './protocol'
import { deleteView, syncOf, tombstoneView, view } from '../test/fakes'

const CHAT = 'aaaaaaaaaaaaaaaaaaaaaaaa'
const PHOTO = { id: 'p1', mime: 'image/jpeg', size: 99, w: 800, h: 600 }

let db: HdraDb
let n = 0
beforeEach(() => {
  db = new HdraDb(`deletes-${++n}`)
})
afterEach(async () => {
  await db.delete()
})

function live(seq: number, senderId = 'amina'): StoredMessage {
  return {
    conversationId: CHAT,
    seq,
    senderId,
    clientMsgId: `c-${seq}`,
    type: 'TEXT',
    body: `m${seq}`,
    unreadable: false,
    ts: seq,
  }
}

/** The DELETE event as the live `msg` frame brings it. */
function liveDelete(seq: number, targetSeq: number, senderId = 'amina'): StoredMessage {
  return {
    ...live(seq, senderId),
    clientMsgId: `delete:${targetSeq}`,
    type: 'DELETE',
    body: null,
    targetSeq,
  }
}

/** A sync answering with exactly these views for CHAT. */
function answering(...views: MessageView[]) {
  const response = syncOf([{ id: CHAT, seqs: [] }])
  response.conversations[0].messages = views
  response.conversations[0].lastSeq = views.at(-1)?.seq ?? 0
  return response
}

async function row(seq: number) {
  return db.messages.get([CHAT, seq])
}

function expectDeleted(message: StoredMessage | undefined) {
  expect(message).toBeDefined()
  expect(message).toMatchObject({ deleted: true, body: null, unreadable: false })
  expect(message?.media).toBeUndefined()
}

describe('Delete for everyone in the store (4.4)', () => {
  it('a live event whose target is held turns the target into a tombstone and counts toward the cursor', async () => {
    const store = new MessageStore(db, vi.fn().mockResolvedValue(syncOf([])), 'youssef')
    const changed: string[] = []
    store.onChange((id) => changed.push(id))
    await store.receive(live(1))
    await store.receive(live(2))

    await store.receive(liveDelete(3, 1))

    expectDeleted(await row(1))
    expect((await row(1))?.type).toBe('TEXT')
    expect(await row(2)).toMatchObject({ body: 'm2' })
    expect(await row(3)).toMatchObject({ type: 'DELETE', targetSeq: 1 })
    expect(await store.cursor(CHAT)).toBe(3)
    expect(changed).toEqual([CHAT, CHAT, CHAT])
  })

  it('a sync event deletes a held image and reports its media as gone', async () => {
    const sync = vi.fn().mockResolvedValue(answering(deleteView(2, 1)))
    const store = new MessageStore(db, sync, 'youssef')
    const gone = vi.fn()
    store.onMediaGone(gone)
    await store.receive({ ...live(1), type: 'IMAGE', body: null, media: PHOTO })

    await store.requestSync()

    expectDeleted(await row(1))
    expect((await row(1))?.type).toBe('IMAGE')
    expect(gone).toHaveBeenCalledWith(CHAT, 'p1')
    expect(await store.cursor(CHAT)).toBe(2)
  })

  it('an event for a message never held is kept hidden; the target arriving later shows deleted', async () => {
    const store = new MessageStore(db, vi.fn().mockResolvedValue(syncOf([])), 'youssef')
    await store.receive(live(1))
    await store.receive(liveDelete(2, 1))
    // Late joiner style: an event whose target this device never had (and never will).
    await store.receive(liveDelete(3, 0))

    expect(await row(0)).toBeUndefined()
    expect(await store.cursor(CHAT)).toBe(3)

    // Event before its original: the original then arrives out of order.
    const store2 = new MessageStore(
      db,
      vi.fn().mockResolvedValue(answering(view(10), view(11))),
      'youssef',
    )
    await db.cursors.put({ conversationId: CHAT, seq: 9 })
    await store2.receive(liveDelete(12, 10))
    await store2.requestSync('gaps')

    expectDeleted(await row(10))
    expect(await row(11)).toMatchObject({ body: 'm11' })
    expect(await store2.cursor(CHAT)).toBe(12)
  })

  it('a live original arriving after the event was synced is stored deleted', async () => {
    const sync = vi.fn().mockResolvedValue(answering(deleteView(5, 4)))
    const store = new MessageStore(db, sync, 'youssef')
    await store.requestSync()

    await store.receive(live(4))

    expectDeleted(await row(4))
  })

  it('a tombstone from sync replaces a held original, and a stale live copy afterwards does not undo it', async () => {
    const gone = vi.fn()
    const sync = vi
      .fn()
      .mockResolvedValue(answering(tombstoneView(1, 'amina', 'IMAGE'), deleteView(2, 1)))
    const store = new MessageStore(db, sync, 'youssef')
    store.onMediaGone(gone)
    await store.receive({ ...live(1), type: 'IMAGE', body: null, media: PHOTO })

    await store.requestSync()
    await store.receive({ ...live(1), type: 'IMAGE', body: null, media: PHOTO })

    expectDeleted(await row(1))
    expect(gone).toHaveBeenCalledTimes(1)
  })

  it('a tombstone stored first stays a tombstone when the original arrives live later', async () => {
    const store = new MessageStore(
      db,
      vi.fn().mockResolvedValue(answering(tombstoneView(1))),
      'youssef',
    )
    await store.requestSync()
    await store.receive(live(1))
    expectDeleted(await row(1))
  })

  it('duplicate events, and the same sync answered twice, change nothing more', async () => {
    const sync = vi.fn().mockResolvedValue(answering(tombstoneView(1), view(2), deleteView(3, 1)))
    const store = new MessageStore(db, sync, 'youssef')
    await store.requestSync()
    const changed = vi.fn()
    store.onChange(changed)

    await store.receive(liveDelete(3, 1))
    await store.requestSync()

    expectDeleted(await row(1))
    expect(await row(2)).toMatchObject({ body: 'm2' })
    expect(await db.messages.count()).toBe(3)
    expect(await store.cursor(CHAT)).toBe(3)
    // The repeat live event is not a change; the sync answer always notifies.
    expect(changed).toHaveBeenCalledTimes(1)
  })

  it('an event filling the only gap ends gap repair: no endless re-fetch', async () => {
    const sync = vi.fn().mockResolvedValue(answering(view(2)))
    const store = new MessageStore(db, sync, 'youssef')
    await store.receive(live(1))

    await store.receive(liveDelete(3, 1))

    expect(sync).toHaveBeenCalledTimes(1)
    expect(await store.cursor(CHAT)).toBe(3)
  })

  it('markDeleted (the 204 of my own delete) makes a tombstone once; an unknown seq is a no-op', async () => {
    const store = new MessageStore(db, vi.fn(), 'youssef')
    const gone = vi.fn()
    store.onMediaGone(gone)
    await store.receive({ ...live(1, 'youssef'), type: 'IMAGE', body: null, media: PHOTO })
    const changed = vi.fn()
    store.onChange(changed)

    await store.markDeleted(CHAT, 1)
    await store.markDeleted(CHAT, 1)
    await store.markDeleted(CHAT, 7)

    expectDeleted(await row(1))
    expect(await row(7)).toBeUndefined()
    expect(gone).toHaveBeenCalledTimes(1)
    expect(changed).toHaveBeenCalledTimes(1)
    // The event that follows the 204 is still taken in.
    await store.receive(liveDelete(2, 1, 'youssef'))
    expect(await store.cursor(CHAT)).toBe(2)
  })

  it('stops reporting gone media once unsubscribed', async () => {
    const store = new MessageStore(db, vi.fn(), 'youssef')
    const gone = vi.fn()
    store.onMediaGone(gone)()
    await store.receive({ ...live(1), type: 'IMAGE', body: null, media: PHOTO })
    await store.receive(liveDelete(2, 1))
    expect(gone).not.toHaveBeenCalled()
  })

  it('two tabs taking the event and its original at the same moment still converge', async () => {
    for (let round = 0; round < 10; round++) {
      const id = `${round}`.padStart(24, 'c')
      const tabA = new MessageStore(db, vi.fn().mockResolvedValue(syncOf([])), 'youssef')
      const tabB = new MessageStore(db, vi.fn().mockResolvedValue(syncOf([])), 'youssef')
      await Promise.all([
        tabA.receive({ ...live(1), conversationId: id }),
        tabB.receive({ ...liveDelete(2, 1), conversationId: id }),
      ])
      expectDeleted(await db.messages.get([id, 1]))
    }
  })
})
