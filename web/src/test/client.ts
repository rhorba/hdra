import { ChatSocket } from '../core/chatSocket'
import { HdraDb } from '../core/db'
import { HdraClient } from '../core/hdraClient'
import type { PutFn } from '../core/mediaUpload'
import { MessageStore } from '../core/messageStore'
import { OutboxQueue } from '../core/outbox'
import { FakeApi, FakeSocket, syncOf } from './fakes'

let n = 0

/** A real HdraClient over a fresh database, FakeSocket and FakeApi: screens are tested against the real data path. */
export function testClient(me = 'youssef') {
  const db = new HdraDb(`ui-${++n}-${me}`)
  const api = new FakeApi()
  const socket = new ChatSocket({
    url: 'ws://x/ws',
    tokens: { getAccessToken: async () => 'tok' },
    deviceId: 'dev',
    createSocket: (url) => new FakeSocket(url),
    random: () => 0,
  })
  let id = 0
  const outbox = new OutboxQueue(db, (f) => socket.send(f), {
    newId: () => `c${++id}`,
    retryMs: 20,
  })
  const store = new MessageStore(db, async () => syncOf([]), me)
  /** Story 4.1: each PUT waits here until the test settles it. */
  const puts: Array<{
    progress: (fraction: number) => void
    resolve: () => void
    reject: (e: Error) => void
  }> = []
  const put: PutFn = (_target, _body, progress) =>
    new Promise((resolve, reject) => puts.push({ progress, resolve, reject }))
  let blobs = 0
  const client = new HdraClient({
    me,
    db,
    api,
    socket,
    outbox,
    store,
    receiptDelayMs: 5,
    uploads: {
      // jsdom cannot decode: every photo "encodes" to itself at 800 × 600.
      encode: async (file) => ({ blob: file, w: 800, h: 600 }),
      put,
      urls: { create: () => `blob:local-${++blobs}`, revoke: () => undefined },
    },
  })
  return {
    client,
    db,
    api,
    puts,
    async cleanup() {
      client.stop()
      await db.delete()
    },
  }
}
