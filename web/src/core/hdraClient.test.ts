import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ChatSocket } from './chatSocket'
import { HdraDb } from './db'
import { HdraClient } from './hdraClient'
import { MessageStore } from './messageStore'
import { OutboxQueue } from './outbox'
import { FakeApi, FakeSocket, conversation, syncOf } from '../test/fakes'
import type { Auth } from './auth'
import type { SyncFetch } from './sync'

const CHAT = 'aaaaaaaaaaaaaaaaaaaaaaaa'

let db: HdraDb
let n = 0
let sync: ReturnType<typeof vi.fn<SyncFetch>>
let api: FakeApi

function client(periodicSyncMs = 60_000, receiptDelayMs = 5) {
  const socket = new ChatSocket({
    url: 'ws://x/ws',
    tokens: { getAccessToken: async () => 'tok' },
    deviceId: 'dev',
    createSocket: (url) => new FakeSocket(url),
    random: () => 0,
  })
  let id = 0
  const outbox = new OutboxQueue(db, (f) => socket.send(f), { newId: () => `c${++id}` })
  const store = new MessageStore(db, sync, 'youssef')
  return new HdraClient({
    me: 'youssef',
    db,
    api,
    socket,
    outbox,
    store,
    periodicSyncMs,
    receiptDelayMs,
  })
}

async function online(c: HdraClient) {
  c.start()
  await vi.waitFor(() => expect(FakeSocket.all.length).toBeGreaterThan(0))
  const ws = FakeSocket.latest()
  ws.open()
  ws.receive({ type: 'authenticated', userId: 'youssef' })
  return ws
}

beforeEach(() => {
  FakeSocket.all = []
  db = new HdraDb(`client-${++n}`)
  sync = vi.fn<SyncFetch>().mockResolvedValue(syncOf([]))
  api = new FakeApi()
})
afterEach(async () => {
  await db.delete()
})

describe('HdraClient', () => {
  it('on connect resends what is pending, then syncs', async () => {
    const c = client()
    await c.send(CHAT, 'written offline')
    const ws = await online(c)

    await vi.waitFor(() => expect(sync).toHaveBeenCalledWith({}))
    expect(ws.sent[1]).toMatchObject({ type: 'send', clientMsgId: 'c1', body: 'written offline' })
    expect(c.status).toBe('online')
    c.stop()
  })

  it('an ack moves the message from the outbox into the store at its seq', async () => {
    const c = client()
    const ws = await online(c)
    await c.send(CHAT, 'salam')
    ws.receive({ type: 'ack', clientMsgId: 'c1', seq: 1, serverTs: 1234 })

    await vi.waitFor(async () => expect(await c.store.messages(CHAT)).toHaveLength(1))
    expect((await c.store.messages(CHAT))[0]).toEqual({
      conversationId: CHAT,
      seq: 1,
      senderId: 'youssef',
      clientMsgId: 'c1',
      type: 'TEXT',
      body: 'salam',
      unreadable: false,
      ts: 1234,
    })
    expect(await c.outbox.pending()).toEqual([])
    // A repeat ack for the same message adds nothing.
    ws.receive({ type: 'ack', clientMsgId: 'c1', seq: 1, serverTs: 1234 })
    await new Promise((r) => setTimeout(r, 20))
    expect(await c.store.messages(CHAT)).toHaveLength(1)
    c.stop()
  })

  it('an image ack and a live image keep their media and no body (4.1)', async () => {
    const c = client()
    const ws = await online(c)
    const media = { id: 'm1', mime: 'image/jpeg', size: 1234, w: 800, h: 600 }
    await c.outbox.enqueueImage(CHAT, media, 'img-1')
    ws.receive({ type: 'ack', clientMsgId: 'img-1', seq: 1, serverTs: 10 })
    ws.receive({
      type: 'msg',
      conversationId: CHAT,
      seq: 2,
      senderId: 'amina',
      clientMsgId: 'x',
      messageType: 'IMAGE',
      body: '',
      serverTs: 11,
      media: { ...media, id: 'm2' },
    })

    await vi.waitFor(async () => expect(await c.store.messages(CHAT)).toHaveLength(2))
    const [mine, theirs] = await c.store.messages(CHAT)
    expect(mine).toMatchObject({ seq: 1, body: null, media })
    expect(theirs).toMatchObject({ seq: 2, body: null, media: { id: 'm2' } })
    c.stop()
  })

  it('a live DELETE event buries the held image, releases its URLs, and is kept hidden (4.4)', async () => {
    const c = client()
    const forget = vi.spyOn(c.mediaUrls, 'forget')
    const ws = await online(c)
    const media = { id: 'm2', mime: 'image/jpeg', size: 1234, w: 800, h: 600 }
    ws.receive({
      type: 'msg',
      conversationId: CHAT,
      seq: 1,
      senderId: 'amina',
      clientMsgId: 'x',
      messageType: 'IMAGE',
      body: '',
      serverTs: 11,
      media,
    })
    ws.receive({
      type: 'msg',
      conversationId: CHAT,
      seq: 2,
      senderId: 'amina',
      clientMsgId: 'delete:1',
      messageType: 'DELETE',
      body: '',
      serverTs: 12,
      targetSeq: 1,
    })

    await vi.waitFor(async () => expect(await c.store.cursor(CHAT)).toBe(2))
    const [target, event] = await c.store.messages(CHAT)
    expect(target).toMatchObject({ seq: 1, type: 'IMAGE', deleted: true, body: null })
    expect(target.media).toBeUndefined()
    expect(event).toMatchObject({ seq: 2, type: 'DELETE', targetSeq: 1, body: null })
    expect(forget).toHaveBeenCalledWith(CHAT, 'm2')
    c.stop()
  })

  it('deleteMessage asks the server and marks the message deleted on 204 (4.4)', async () => {
    const c = client()
    await c.store.receive({
      conversationId: CHAT,
      seq: 1,
      senderId: 'youssef',
      clientMsgId: 'c1',
      type: 'TEXT',
      body: 'oops',
      unreadable: false,
      ts: 1,
    })

    expect(await c.deleteMessage(CHAT, 1)).toBe('deleted')

    expect(api.deletes).toEqual([`${CHAT}/1`])
    expect((await c.store.messages(CHAT))[0]).toMatchObject({ deleted: true, body: null })
    c.stop()
  })

  it('live messages, receipts and send errors reach the store and the outbox', async () => {
    const c = client()
    const ws = await online(c)
    await vi.waitFor(() => expect(sync).toHaveBeenCalledTimes(1))
    await c.send(CHAT, 'to a chat I left')

    ws.receive({
      type: 'msg',
      conversationId: CHAT,
      seq: 1,
      senderId: 'amina',
      clientMsgId: 'x',
      messageType: 'TEXT',
      body: 'hi',
      serverTs: 5,
    })
    ws.receive({ type: 'receipt', conversationId: CHAT, userId: 'amina', upToSeq: 1, kind: 'READ' })
    ws.receive({ type: 'error', clientMsgId: 'c1', code: 'NOT_MEMBER' })
    ws.receive({ type: 'error', code: 'MALFORMED' })
    ws.receive({ type: 'typing', conversationId: CHAT, userId: 'amina' })

    await vi.waitFor(async () => expect((await c.outbox.pending())[0]?.state).toBe('failed'))
    await vi.waitFor(async () =>
      expect((await c.store.readState(CHAT))?.members[0]?.lastReadSeq).toBe(1),
    )
    expect((await c.store.messages(CHAT))[0]).toMatchObject({ seq: 1, body: 'hi' })
    expect(sync).toHaveBeenCalledTimes(1)
    c.stop()
  })

  it('syncs periodically while online, and not after stop', async () => {
    const c = client(30)
    await online(c)
    await vi.waitFor(() => expect(sync.mock.calls.length).toBeGreaterThanOrEqual(3))
    c.stop()
    const calls = sync.mock.calls.length
    await new Promise((r) => setTimeout(r, 100))
    expect(sync.mock.calls.length).toBeLessThanOrEqual(calls + 1)
    expect(c.status).toBe('offline')
  })

  it('reports status changes', async () => {
    const c = client()
    const seen: string[] = []
    c.onStatus((s) => seen.push(s))
    const ws = await online(c)
    ws.drop(4409)
    expect(seen).toEqual(['connecting', 'online', 'replaced'])
    c.stop()
  })

  it('on connect refreshes the conversations; a message for an unknown one refreshes again', async () => {
    api.list = [conversation(CHAT)]
    const c = client()
    const ws = await online(c)
    await vi.waitFor(async () => expect(await db.conversations.get(CHAT)).toBeDefined())
    expect(api.listCalls).toBe(1)

    const other = 'bbbbbbbbbbbbbbbbbbbbbbbb'
    api.list.push(conversation(other, { peer: 'salma' }))
    ws.receive({
      type: 'msg',
      conversationId: other,
      seq: 1,
      senderId: 'salma',
      clientMsgId: 'x',
      messageType: 'TEXT',
      body: 'hi',
      serverTs: 5,
    })
    await vi.waitFor(async () => expect(await db.conversations.get(other)).toBeDefined())
    expect(api.listCalls).toBe(2)
    c.stop()
  })

  it('reports DELIVERED for what arrives and READ for what the user looks at', async () => {
    const c = client(60_000, 250)
    const ws = await online(c)
    for (const seq of [1, 2]) {
      ws.receive({
        type: 'msg',
        conversationId: CHAT,
        seq,
        senderId: 'amina',
        clientMsgId: `x${seq}`,
        messageType: 'TEXT',
        body: 'hi',
        serverTs: 5,
      })
    }
    await vi.waitFor(() =>
      expect(ws.sent.filter((f) => f.type === 'receipt')).toEqual([
        { type: 'receipt', conversationId: CHAT, upToSeq: 2, kind: 'DELIVERED' },
      ]),
    )

    await c.markRead(CHAT)
    await vi.waitFor(() =>
      expect(ws.sent.at(-1)).toEqual({
        type: 'receipt',
        conversationId: CHAT,
        upToSeq: 2,
        kind: 'READ',
      }),
    )
    // Applied locally just after the send succeeds: wait for it rather than racing it.
    await vi.waitFor(async () => expect((await c.store.readState(CHAT))?.myLastReadSeq).toBe(2))
    c.stop()
  })

  it('a failed sync on connect still sends the held receipts (3.3 review)', async () => {
    sync.mockRejectedValue(new Error('503'))
    const c = client(60_000, 60_000)
    await c.store.receive({
      conversationId: CHAT,
      seq: 1,
      senderId: 'amina',
      clientMsgId: 'x',
      body: 'hi',
      unreadable: false,
      ts: 1,
    })
    const ws = await online(c)

    await vi.waitFor(() =>
      expect(ws.sent).toContainEqual({
        type: 'receipt',
        conversationId: CHAT,
        upToSeq: 1,
        kind: 'DELIVERED',
      }),
    )
    c.stop()
  })

  it('open() builds a client for the user, with its own database and device id', async () => {
    const auth = { getAccessToken: async () => null } as unknown as Auth
    const c = await HdraClient.open(
      auth,
      { oidcAuthority: '', oidcClientId: '', apiUrl: '', wsUrl: 'ws://x/ws' },
      'open-user',
      sync,
    )
    expect(c.me).toBe('open-user')
    expect(c.status).toBe('offline')
    expect(await new HdraDb('open-user').meta.get('deviceId')).toBeDefined()
    await new HdraDb('open-user').delete()
  })

  it('fetches the flags on every authenticated connect; a failure hides them and holds nothing back (5.1)', async () => {
    api.flagList = ['ai-summary']
    const c = client()
    const ws = await online(c)
    await vi.waitFor(() => expect(c.flags.has('ai-summary')).toBe(true))

    api.flagList = new Error('down')
    ws.receive({ type: 'authenticated', userId: 'youssef' })
    await vi.waitFor(() => expect(c.flags.has('ai-summary')).toBe(false))
    expect(api.flagCalls).toBe(2)
    await vi.waitFor(() => expect(sync).toHaveBeenCalledTimes(2))
    c.stop()
  })

  it('a changed group re-reads the list and syncs, so the ticks follow the new members (7.1)', async () => {
    const c = client()
    const ws = await online(c)
    await vi.waitFor(() => expect(sync).toHaveBeenCalledTimes(1))
    await vi.waitFor(() => expect(api.listCalls).toBe(1))
    api.list = [conversation(CHAT, { type: 'GROUP', title: 'Family' })]

    ws.receive({ type: 'conversation', conversationId: CHAT })

    await vi.waitFor(async () => expect((await db.conversations.get(CHAT))?.title).toBe('Family'))
    await vi.waitFor(() => expect(sync).toHaveBeenCalledTimes(2))
    c.stop()
  })

  it('a group setting stores the server answer; a summary is asked with the cursor given (5.2)', async () => {
    const group = { ...conversation(CHAT, { type: 'GROUP', title: 'Family' }) }
    api.list = [group]
    api.summaryAnswers = [{ summary: 's', messageCount: 1, fromSeq: 3, toSeq: 3 }]
    const c = client()

    await c.setSummaryEnabled(CHAT, true)
    expect((await db.conversations.get(CHAT))?.summaryEnabled).toBe(true)
    expect(await c.summarise(CHAT, 2)).toMatchObject({ summary: 's' })
    expect(api.summaries).toEqual([`${CHAT}@2`])
    c.stop()
  })
})
