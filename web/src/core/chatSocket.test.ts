import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ChatSocket, type SocketStatus } from './chatSocket'
import { FakeSocket } from '../test/fakes'

function setup(tokens: Array<string | null> = ['t1', 't2', 't3', 't4']) {
  const getAccessToken = vi.fn(async () => tokens.shift() ?? null)
  const socket = new ChatSocket({
    url: 'ws://localhost:5173/ws',
    tokens: { getAccessToken },
    deviceId: 'dev-1',
    createSocket: (url) => new FakeSocket(url),
    random: () => 0,
    now: () => Date.now(),
  })
  const statuses: SocketStatus[] = []
  socket.onStatus((s) => statuses.push(s))
  const frames: unknown[] = []
  socket.onFrame((f) => frames.push(f))
  return { socket, getAccessToken, statuses, frames }
}

async function connected(socket: ChatSocket) {
  socket.start()
  await vi.waitFor(() => expect(FakeSocket.all.length).toBeGreaterThan(0))
  const ws = FakeSocket.latest()
  ws.open()
  ws.receive({ type: 'authenticated', userId: 'u1' })
  return ws
}

beforeEach(() => {
  vi.useFakeTimers()
  FakeSocket.all = []
})
afterEach(() => {
  vi.useRealTimers()
})

describe('ChatSocket', () => {
  it('authenticates with the first frame, token and device in the body, never the URL', async () => {
    const { socket, statuses, frames } = setup()
    const ws = await connected(socket)

    expect(ws.url).toBe('ws://localhost:5173/ws')
    expect(ws.sent[0]).toEqual({ type: 'auth', accessToken: 't1', deviceId: 'dev-1' })
    expect(statuses).toEqual(['connecting', 'online'])
    expect(socket.status).toBe('online')
    expect(frames).toEqual([{ type: 'authenticated', userId: 'u1' }])
  })

  it('sends only once authenticated', async () => {
    const { socket } = setup()
    socket.start()
    await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(1))
    const ws = FakeSocket.latest()
    ws.open()
    expect(socket.send({ type: 'typing', conversationId: 'c' })).toBe(false)

    ws.receive({ type: 'authenticated', userId: 'u1' })
    expect(socket.send({ type: 'typing', conversationId: 'c' })).toBe(true)
    expect(ws.types()).toEqual(['auth', 'typing'])
  })

  it('pings every 25 s and drops unknown frames', async () => {
    const { socket, frames } = setup()
    const ws = await connected(socket)
    ws.receive({ type: 'reauth' })
    ws.onmessage?.(new MessageEvent('message', { data: 'not json' }))

    await vi.advanceTimersByTimeAsync(25_000)
    ws.receive({ type: 'pong' })
    await vi.advanceTimersByTimeAsync(25_000)

    expect(ws.types()).toEqual(['auth', 'ping', 'ping'])
    expect(frames).toEqual([{ type: 'authenticated', userId: 'u1' }, { type: 'pong' }])
  })

  it('reconnects after a drop with backoff that doubles, and resets once back online', async () => {
    const { socket, statuses } = setup(['t1', 't2', 't3', 't4'])
    const ws = await connected(socket)

    ws.drop(1006)
    expect(statuses.at(-1)).toBe('offline')
    // random() = 0: half of 1 s, then half of 2 s.
    await vi.advanceTimersByTimeAsync(499)
    expect(FakeSocket.all).toHaveLength(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(FakeSocket.all).toHaveLength(2)

    FakeSocket.latest().drop(1006)
    await vi.advanceTimersByTimeAsync(999)
    expect(FakeSocket.all).toHaveLength(2)
    await vi.advanceTimersByTimeAsync(1)
    expect(FakeSocket.all).toHaveLength(3)

    const third = FakeSocket.latest()
    third.open()
    third.receive({ type: 'authenticated', userId: 'u1' })
    third.drop(1006)
    await vi.advanceTimersByTimeAsync(500)
    expect(FakeSocket.all).toHaveLength(4)
  })

  it('caps the backoff at 30 s', async () => {
    const { socket } = setup(Array.from({ length: 12 }, (_, i) => `t${i}`))
    socket.start()
    for (let i = 0; i < 8; i++) {
      await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(i + 1))
      FakeSocket.latest().drop(1006)
      await vi.advanceTimersByTimeAsync(15_000)
    }
    expect(FakeSocket.all).toHaveLength(9)
  })

  it('on 4401 (token expired) reconnects with a fresh token', async () => {
    const { socket, getAccessToken } = setup(['old', 'fresh'])
    const ws = await connected(socket)

    ws.drop(4401)
    await vi.advanceTimersByTimeAsync(500)
    await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(2))
    FakeSocket.latest().open()

    expect(getAccessToken).toHaveBeenCalledTimes(2)
    expect(FakeSocket.latest().sent[0]).toMatchObject({ type: 'auth', accessToken: 'fresh' })
  })

  it('on 4409 gives way to the newer socket for this device and stays down', async () => {
    const { socket, statuses } = setup()
    const ws = await connected(socket)

    ws.drop(4409)
    await vi.advanceTimersByTimeAsync(60_000)

    expect(statuses.at(-1)).toBe('replaced')
    expect(FakeSocket.all).toHaveLength(1)
  })

  it('on 4429 (too many devices) says so and retries from the longest backoff until a slot frees', async () => {
    const { socket, statuses } = setup(['t1', 't2', 't3', 't4'])
    socket.start()
    await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(1))
    FakeSocket.latest().open()

    FakeSocket.latest().drop(4429)
    expect(statuses.at(-1)).toBe('tooManyConnections')
    // random() = 0: half of the 30 s ceiling, not half of 1 s.
    await vi.advanceTimersByTimeAsync(14_999)
    expect(FakeSocket.all).toHaveLength(1)
    await vi.advanceTimersByTimeAsync(1)
    await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(2))
    // Still too many while the retry is in flight: no flicker back to "connecting".
    expect(socket.status).toBe('tooManyConnections')

    FakeSocket.latest().open()
    FakeSocket.latest().drop(4429)
    await vi.advanceTimersByTimeAsync(14_999)
    expect(FakeSocket.all).toHaveLength(2)
    await vi.advanceTimersByTimeAsync(1)
    await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(3))

    const third = FakeSocket.latest()
    third.open()
    third.receive({ type: 'authenticated', userId: 'u1' })
    expect(statuses).toEqual(['connecting', 'tooManyConnections', 'online'])

    // Back online, the backoff starts over: a later drop retries after half a second.
    third.drop(1006)
    expect(statuses.at(-1)).toBe('offline')
    await vi.advanceTimersByTimeAsync(500)
    expect(FakeSocket.all).toHaveLength(4)
  })

  it('stop() during a 4429 wait cancels the retry and leaves the socket offline', async () => {
    const { socket, statuses } = setup(['t1', 't2'])
    socket.start()
    await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(1))
    FakeSocket.latest().drop(4429)
    expect(statuses.at(-1)).toBe('tooManyConnections')

    socket.stop()
    await vi.advanceTimersByTimeAsync(30_000)

    expect(FakeSocket.all).toHaveLength(1)
    expect(socket.status).toBe('offline')
  })

  it('jitters the 4429 retry between half and all of the longest backoff', async () => {
    const socket = new ChatSocket({
      url: 'ws://x/ws',
      tokens: { getAccessToken: async () => 't' },
      deviceId: 'd',
      createSocket: (url) => new FakeSocket(url),
      random: () => 0.999,
      backoffMaxMs: 10_000,
    })
    socket.start()
    await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(1))
    FakeSocket.latest().drop(4429)

    await vi.advanceTimersByTimeAsync(9_990)
    expect(FakeSocket.all).toHaveLength(1)
    await vi.advanceTimersByTimeAsync(10)
    await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(2))
  })

  it('without a token it is signed out and opens nothing', async () => {
    const { socket, statuses } = setup([null])
    socket.start()
    await vi.waitFor(() => expect(statuses.at(-1)).toBe('signedOut'))
    expect(FakeSocket.all).toHaveLength(0)
  })

  it('gives up on a socket silent for 60 s and reconnects', async () => {
    const { socket } = setup()
    const ws = await connected(socket)

    await vi.advanceTimersByTimeAsync(50_000)
    expect(ws.closedWith).toBeNull()
    await vi.advanceTimersByTimeAsync(25_000)
    expect(ws.closedWith).toBe(4000)
    await vi.advanceTimersByTimeAsync(500)
    expect(FakeSocket.all).toHaveLength(2)
    // A late close event from the dead socket changes nothing.
    ws.drop(1006)
    await vi.advanceTimersByTimeAsync(30_000)
    expect(FakeSocket.all).toHaveLength(2)
  })

  it('stop() closes and never reconnects, even if stopped while fetching a token', async () => {
    const { socket, statuses } = setup()
    const ws = await connected(socket)
    socket.stop()
    expect(ws.closedWith).toBe(1000)
    ws.drop(1000)
    await vi.advanceTimersByTimeAsync(60_000)
    expect(FakeSocket.all).toHaveLength(1)
    expect(statuses.at(-1)).toBe('offline')

    socket.start()
    socket.stop()
    await vi.advanceTimersByTimeAsync(1_000)
    expect(FakeSocket.all).toHaveLength(1)
  })

  it('a token fetch that throws backs off and tries again', async () => {
    const getAccessToken = vi
      .fn()
      .mockRejectedValueOnce(new Error('keycloak down'))
      .mockResolvedValue('t')
    const socket = new ChatSocket({
      url: 'ws://x/ws',
      tokens: { getAccessToken },
      deviceId: 'd',
      createSocket: (url) => new FakeSocket(url),
      random: () => 0,
    })
    socket.start()
    await vi.waitFor(() => expect(socket.status).toBe('offline'))
    expect(FakeSocket.all).toHaveLength(0)
    await vi.advanceTimersByTimeAsync(500)
    await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(1))
  })

  it('a socket URL the browser rejects backs off instead of hanging in connecting', async () => {
    let fail = true
    const socket = new ChatSocket({
      url: 'nonsense',
      tokens: { getAccessToken: async () => 't' },
      deviceId: 'd',
      createSocket: (url) => {
        if (fail) throw new SyntaxError('bad url')
        return new FakeSocket(url)
      },
      random: () => 0,
    })
    socket.start()
    await vi.waitFor(() => expect(socket.status).toBe('offline'))
    fail = false
    await vi.advanceTimersByTimeAsync(500)
    await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(1))
  })

  it('a connection that goes silent before authenticated is dropped too, and never pings unauthenticated', async () => {
    const { socket } = setup()
    socket.start()
    await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(1))
    const ws = FakeSocket.latest()
    ws.open()

    await vi.advanceTimersByTimeAsync(75_000)
    expect(ws.types()).toEqual(['auth'])
    expect(ws.closedWith).toBe(4000)
    await vi.advanceTimersByTimeAsync(500)
    expect(FakeSocket.all).toHaveLength(2)
  })

  it('start() twice opens one socket', async () => {
    const { socket } = setup()
    socket.start()
    socket.start()
    await vi.waitFor(() => expect(FakeSocket.all).toHaveLength(1))
    await vi.advanceTimersByTimeAsync(10)
    expect(FakeSocket.all).toHaveLength(1)
  })
})
