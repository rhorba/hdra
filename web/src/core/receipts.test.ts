import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { HdraDb, type StoredMessage } from './db'
import { MessageStore } from './messageStore'
import type { ClientFrame } from './protocol'
import { ReceiptSender } from './receipts'
import { syncOf } from '../test/fakes'

const CHAT = 'chat'
let db: HdraDb
let n = 0
let store: MessageStore
let sent: ClientFrame[]
let online: boolean

function sender(delayMs = 5) {
  return new ReceiptSender(
    store,
    (frame) => {
      if (online) sent.push(frame)
      return online
    },
    'youssef',
    { delayMs },
  )
}

function msg(seq: number, senderId = 'amina', conversationId = CHAT): StoredMessage {
  return { conversationId, seq, senderId, clientMsgId: null, body: 'x', unreadable: false, ts: seq }
}

beforeEach(() => {
  db = new HdraDb(`receipts-${++n}`)
  store = new MessageStore(db, async () => syncOf([]), 'youssef')
  sent = []
  online = true
})
afterEach(async () => {
  await db.delete()
})

describe('ReceiptSender', () => {
  it('one DELIVERED per conversation for a burst, up to the cursor', async () => {
    const receipts = sender(250)
    for (const seq of [1, 2, 3]) {
      await store.receive(msg(seq))
      receipts.noteChange(CHAT)
    }
    await store.receive(msg(1, 'amina', 'other'))
    receipts.noteChange('other')

    await vi.waitFor(() => expect(sent).toHaveLength(2))
    expect(sent).toEqual([
      { type: 'receipt', conversationId: CHAT, upToSeq: 3, kind: 'DELIVERED' },
      { type: 'receipt', conversationId: 'other', upToSeq: 1, kind: 'DELIVERED' },
    ])
  })

  it('never reports past a gap, and never the same value twice', async () => {
    const receipts = sender()
    await store.receive(msg(1))
    await store.receive(msg(3)) // 2 is missing: the cursor stays at 1
    receipts.noteChange(CHAT)
    await receipts.flush()
    receipts.noteChange(CHAT)
    await receipts.flush()

    expect(sent).toEqual([{ type: 'receipt', conversationId: CHAT, upToSeq: 1, kind: 'DELIVERED' }])
  })

  it('READ goes up to the cursor, records my read cursor, and is not repeated', async () => {
    const receipts = sender()
    await store.receive(msg(1))
    await store.receive(msg(2))
    await receipts.markRead(CHAT)
    await receipts.flush()
    await receipts.markRead(CHAT)
    await receipts.flush()

    expect(sent).toEqual([{ type: 'receipt', conversationId: CHAT, upToSeq: 2, kind: 'READ' }])
    expect((await store.readState(CHAT))?.myLastReadSeq).toBe(2)

    // After READ 2, a DELIVERED for 2 adds nothing.
    receipts.noteChange(CHAT)
    await receipts.flush()
    expect(sent).toHaveLength(1)
  })

  it('a READ held while offline covers only what was held when the user looked (3.3 review)', async () => {
    const receipts = sender()
    await store.receive(msg(1))
    online = false
    await receipts.markRead(CHAT)
    await receipts.flush()

    // Reconnect: sync brings messages the user never saw, then the held READ goes out.
    await store.receive(msg(2))
    await store.receive(msg(3))
    online = true
    await receipts.flush()

    expect(sent.filter((f) => f.type === 'receipt' && f.kind === 'READ')).toEqual([
      { type: 'receipt', conversationId: CHAT, upToSeq: 1, kind: 'READ' },
    ])
    expect((await store.readState(CHAT))?.myLastReadSeq).toBe(1)
  })

  it('after a reconnect, what this session reported is sent again', async () => {
    const receipts = sender()
    await store.receive(msg(1))
    await store.receive(msg(2))
    receipts.noteChange(CHAT)
    await receipts.flush()
    await store.receive(msg(3))
    await receipts.markRead(CHAT)
    await receipts.flush()
    sent = []

    receipts.resendAfterReconnect()

    expect(sent).toEqual([
      { type: 'receipt', conversationId: CHAT, upToSeq: 2, kind: 'DELIVERED' },
      { type: 'receipt', conversationId: CHAT, upToSeq: 3, kind: 'READ' },
    ])
  })

  it('READ is not sent below what another of my devices already read', async () => {
    const receipts = sender()
    await store.receive(msg(1))
    await store.applyReceipt(CHAT, 'youssef', 5, 'READ')

    await receipts.markRead(CHAT)
    await receipts.flush()

    expect(sent).toEqual([])
  })

  it('nothing to report for an empty conversation', async () => {
    const receipts = sender()
    receipts.noteChange(CHAT)
    await receipts.markRead(CHAT)
    await receipts.flush()
    expect(sent).toEqual([])
  })

  it('offline: kept and sent by the next flush', async () => {
    const receipts = sender()
    await store.receive(msg(1))
    online = false
    receipts.noteChange(CHAT)
    await receipts.markRead(CHAT)
    await receipts.flush()
    expect(sent).toEqual([])
    expect((await store.readState(CHAT))?.myLastReadSeq ?? null).toBeNull()

    online = true
    await receipts.flush()
    expect(sent.map((f) => f.type === 'receipt' && f.kind)).toEqual(['DELIVERED', 'READ'])
  })

  it('stop cancels a scheduled flush', async () => {
    const receipts = sender(10)
    await store.receive(msg(1))
    receipts.noteChange(CHAT)
    receipts.stop()
    await new Promise((r) => setTimeout(r, 40))
    expect(sent).toEqual([])
  })
})
