import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { HdraDb } from './db'
import { MAX_BODY_CHARS, OutboxQueue } from './outbox'
import type { ClientFrame } from './protocol'

let db: HdraDb
let n = 0
let online: boolean
let sent: ClientFrame[]
let ids: number

function queue() {
  return new OutboxQueue(
    db,
    (frame) => {
      if (online) sent.push(frame)
      return online
    },
    { newId: () => `c${++ids}`, now: () => 1_000, retryMs: 20 },
  )
}

beforeEach(() => {
  db = new HdraDb(`outbox-${++n}`)
  online = true
  sent = []
  ids = 0
})
afterEach(async () => {
  await db.delete()
})

describe('OutboxQueue', () => {
  it('sends at once with a clientMsgId and keeps the entry until acked', async () => {
    const outbox = queue()
    const entry = await outbox.enqueue('conv', 'salam')

    expect(sent).toEqual([
      {
        type: 'send',
        clientMsgId: 'c1',
        conversationId: 'conv',
        messageType: 'TEXT',
        body: 'salam',
      },
    ])
    expect(await outbox.pending()).toEqual([entry])

    expect(await outbox.ack('c1')).toEqual(entry)
    expect(await outbox.pending()).toEqual([])
    expect(await outbox.ack('c1')).toBeUndefined()
  })

  it('offline, keeps messages across a reload and resends them in order with the same ids', async () => {
    online = false
    const outbox = queue()
    await outbox.enqueue('conv', 'one')
    await outbox.enqueue('conv', 'two')
    await outbox.enqueue('conv', 'three')
    expect(sent).toEqual([])

    online = true
    await queue().flush()
    expect(
      sent.map((f) =>
        f.type === 'send' && f.messageType === 'TEXT' ? [f.clientMsgId, f.body] : f,
      ),
    ).toEqual([
      ['c1', 'one'],
      ['c2', 'two'],
      ['c3', 'three'],
    ])
  })

  it('stops a flush as soon as the socket goes down', async () => {
    online = false
    const outbox = queue()
    await outbox.enqueue('conv', 'one')
    await outbox.enqueue('conv', 'two')
    let budget = 1
    const flaky = new OutboxQueue(db, (frame) => {
      if (budget-- <= 0) return false
      sent.push(frame)
      return true
    })
    await flaky.flush()
    expect(sent).toHaveLength(1)
  })

  it.each(['UNAVAILABLE', 'RATE_LIMITED'] as const)(
    '%s retries the same message later',
    async (code) => {
      const outbox = queue()
      await outbox.enqueue('conv', 'salam')
      await outbox.error('c1', code)
      await outbox.error('c1', code)

      // Two errors, one retry.
      await vi.waitFor(() => expect(sent).toHaveLength(2))
      await new Promise((r) => setTimeout(r, 60))
      expect(sent.map((f) => f.type === 'send' && f.clientMsgId)).toEqual(['c1', 'c1'])
      expect((await outbox.pending())[0].state).toBe('pending')
    },
  )

  it('NOT_MEMBER is final: the message is marked failed and not resent', async () => {
    const outbox = queue()
    await outbox.enqueue('conv', 'salam')
    await outbox.error('c1', 'NOT_MEMBER')
    await outbox.flush()

    expect(sent).toHaveLength(1)
    expect(await outbox.pending()).toMatchObject([{ state: 'failed', error: 'NOT_MEMBER' }])
  })

  it('stop() cancels a scheduled retry', async () => {
    const outbox = queue()
    await outbox.enqueue('conv', 'salam')
    await outbox.error('c1', 'UNAVAILABLE')
    outbox.stop()
    await new Promise((r) => setTimeout(r, 60))
    expect(sent).toHaveLength(1)
  })

  it.each([
    ['blank', '   '],
    ['empty', ''],
    ['too long', 'x'.repeat(MAX_BODY_CHARS + 1)],
  ])('refuses a %s body before queueing', async (_, body) => {
    const outbox = queue()
    await expect(outbox.enqueue('conv', body)).rejects.toThrow(RangeError)
    expect(await outbox.pending()).toEqual([])
  })

  it('accepts exactly 4000 characters and orders messages written in the same millisecond', async () => {
    const outbox = queue()
    const a = await outbox.enqueue('conv', 'x'.repeat(MAX_BODY_CHARS))
    const b = await outbox.enqueue('conv', 'next')
    expect(b.createdAt).toBeGreaterThan(a.createdAt)
  })

  it('defaults to random ids and the clock', async () => {
    const outbox = new OutboxQueue(db, () => true)
    const entry = await outbox.enqueue('conv', 'salam')
    expect(entry.clientMsgId).toMatch(/^[0-9a-f-]{36}$/)
    expect(entry.createdAt).toBeGreaterThan(0)
  })

  it('retry sends a failed message again with the same id, and ignores anything else', async () => {
    const outbox = queue()
    const entry = await outbox.enqueue('conv', 'salam')
    await outbox.error(entry.clientMsgId, 'NOT_MEMBER')
    sent = []

    await outbox.retry(entry.clientMsgId)

    expect(sent).toEqual([
      {
        type: 'send',
        clientMsgId: entry.clientMsgId,
        conversationId: 'conv',
        messageType: 'TEXT',
        body: 'salam',
      },
    ])
    const [again] = await outbox.pending()
    expect(again.state).toBe('pending')
    expect(again.error).toBeUndefined()

    await outbox.retry(entry.clientMsgId) // pending, not failed
    await outbox.retry('unknown')
    expect(sent).toHaveLength(1)
  })

  it('an image goes out as an IMAGE frame and is resent after a reload with the same id (4.1)', async () => {
    online = false
    const media = { id: 'm1', mime: 'image/jpeg', size: 1234, w: 800, h: 600 }
    const entry = await queue().enqueueImage('conv', media, 'img-1')
    expect(entry).toMatchObject({ clientMsgId: 'img-1', body: '', media, state: 'pending' })

    online = true
    await queue().flush()

    expect(sent).toEqual([
      {
        type: 'send',
        clientMsgId: 'img-1',
        conversationId: 'conv',
        messageType: 'IMAGE',
        mediaId: 'm1',
        w: 800,
        h: 600,
      },
    ])
  })

  it('an image without a given id gets a fresh one; a text entry has no media field', async () => {
    const outbox = queue()
    expect(outbox.nextId()).toBe('c1')
    expect(
      (
        await outbox.enqueueImage('conv', {
          id: 'm1',
          mime: 'image/jpeg',
          size: 1234,
          w: 800,
          h: 600,
        })
      ).clientMsgId,
    ).toBe('c2')
    expect('media' in (await outbox.enqueue('conv', 'salam'))).toBe(false)
  })
})
