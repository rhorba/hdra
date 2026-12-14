import type { TokenSource } from './auth'
import { CloseCode, parseServerFrame, type ClientFrame, type ServerFrame } from './protocol'

/**
 * `replaced`: another tab or window took over this device's socket (4409); it stays stopped.
 * `tooManyConnections`: the user is on the maximum number of devices (4429); it keeps retrying slowly.
 */
export type SocketStatus =
  'connecting' | 'online' | 'offline' | 'replaced' | 'tooManyConnections' | 'signedOut'

/** The part of the browser WebSocket used here, so tests can stand in for it. */
export interface WebSocketLike {
  send(data: string): void
  close(code?: number, reason?: string): void
  onopen: ((event: Event) => void) | null
  onmessage: ((event: MessageEvent) => void) | null
  onclose: ((event: CloseEvent) => void) | null
}

export interface ChatSocketOptions {
  url: string
  tokens: TokenSource
  deviceId: string
  createSocket?: (url: string) => WebSocketLike
  random?: () => number
  now?: () => number
  pingMs?: number
  /** Close a socket that has heard nothing for this long (the server's limit: two missed pings). */
  silentMs?: number
  backoffBaseMs?: number
  backoffMaxMs?: number
}

/**
 * ADR-5 ChatSocket: one authenticated socket per device, kept open with a ping every 25 s, reconnected with
 * exponential backoff and jitter. Close 4401 (token expired or rejected) reconnects with a fresh token, since the
 * server never sends `reauth`; 4409 means a newer socket for this device exists, so this one gives way; 4429 means
 * the user has too many devices connected, so it retries at the longest backoff until another device closes.
 */
export class ChatSocket {
  private readonly options: Required<ChatSocketOptions>
  private readonly frameListeners = new Set<(frame: ServerFrame) => void>()
  private readonly statusListeners = new Set<(status: SocketStatus) => void>()
  private socket: WebSocketLike | null = null
  private current: SocketStatus = 'offline'
  private running = false
  private attempts = 0
  private lastHeard = 0
  private reconnectTimer: ReturnType<typeof setTimeout> | null = null
  private pingTimer: ReturnType<typeof setInterval> | null = null

  constructor(options: ChatSocketOptions) {
    this.options = {
      createSocket: (url) => new WebSocket(url),
      random: Math.random,
      now: Date.now,
      pingMs: 25_000,
      silentMs: 60_000,
      backoffBaseMs: 1_000,
      backoffMaxMs: 30_000,
      ...options,
    }
  }

  get status(): SocketStatus {
    return this.current
  }

  onFrame(listener: (frame: ServerFrame) => void): () => void {
    this.frameListeners.add(listener)
    return () => this.frameListeners.delete(listener)
  }

  onStatus(listener: (status: SocketStatus) => void): () => void {
    this.statusListeners.add(listener)
    return () => this.statusListeners.delete(listener)
  }

  start(): void {
    if (this.running) return
    this.running = true
    this.attempts = 0
    void this.connect()
  }

  stop(): void {
    this.running = false
    this.clearTimers()
    const socket = this.socket
    this.socket = null
    socket?.close(1000, 'bye')
    this.setStatus('offline')
  }

  /** False unless authenticated: callers keep what they could not send (the outbox retries on the next connect). */
  send(frame: ClientFrame): boolean {
    if (this.current !== 'online' || !this.socket) return false
    this.socket.send(JSON.stringify(frame))
    return true
  }

  private async connect(): Promise<void> {
    // Retrying after 4429 stays "too many" until a slot frees, rather than flickering through "connecting".
    if (this.current !== 'tooManyConnections') this.setStatus('connecting')
    let token: string | null
    let socket: WebSocketLike
    try {
      token = await this.options.tokens.getAccessToken()
      if (!this.running) return
      if (!token) {
        this.running = false
        this.setStatus('signedOut')
        return
      }
      socket = this.options.createSocket(this.options.url)
    } catch {
      // Identity provider unreachable or a bad socket URL: back off and try again like a dropped socket.
      if (this.running) this.closed(1006)
      return
    }
    this.socket = socket
    socket.onopen = () => {
      this.lastHeard = this.options.now()
      // The silence check runs from open, so a connection that dies before `authenticated` is noticed too.
      this.startHeartbeat(socket)
      socket.send(
        JSON.stringify({ type: 'auth', accessToken: token, deviceId: this.options.deviceId }),
      )
    }
    socket.onmessage = (event) => {
      if (socket !== this.socket) return
      this.lastHeard = this.options.now()
      const frame = parseServerFrame(event.data)
      if (!frame) return
      if (frame.type === 'authenticated') {
        this.attempts = 0
        this.setStatus('online')
      }
      for (const listener of this.frameListeners) listener(frame)
    }
    socket.onclose = (event) => {
      if (socket === this.socket) this.closed(event.code)
    }
  }

  private closed(code: number): void {
    this.socket = null
    this.clearTimers()
    if (!this.running) return
    if (code === CloseCode.REPLACED) {
      this.running = false
      this.setStatus('replaced')
      return
    }
    const { backoffBaseMs, backoffMaxMs, random } = this.options
    let ceiling: number
    if (code === CloseCode.TOO_MANY_CONNECTIONS) {
      // Another device has to close first, which is rarely quick: no point knocking every second.
      this.setStatus('tooManyConnections')
      ceiling = backoffMaxMs
    } else {
      this.setStatus('offline')
      ceiling = Math.min(backoffMaxMs, backoffBaseMs * 2 ** this.attempts)
      this.attempts++
    }
    // Equal jitter: at least half the ceiling, so a node restart does not bring every client back at once.
    const delay = ceiling / 2 + (random() * ceiling) / 2
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null
      if (this.running) void this.connect()
    }, delay)
  }

  private startHeartbeat(socket: WebSocketLike): void {
    if (this.pingTimer) clearInterval(this.pingTimer)
    this.pingTimer = setInterval(() => {
      if (this.options.now() - this.lastHeard >= this.options.silentMs) {
        // Half-open connection: no close event may ever come, so give up on it here.
        socket.close(4000, 'silent')
        if (socket === this.socket) this.closed(4000)
        return
      }
      // A frame before auth would be refused (4401), so pings start once authenticated.
      if (this.current === 'online') socket.send(JSON.stringify({ type: 'ping' }))
    }, this.options.pingMs)
  }

  private clearTimers(): void {
    if (this.pingTimer) clearInterval(this.pingTimer)
    if (this.reconnectTimer) clearTimeout(this.reconnectTimer)
    this.pingTimer = null
    this.reconnectTimer = null
  }

  private setStatus(status: SocketStatus): void {
    if (status === this.current) return
    this.current = status
    for (const listener of this.statusListeners) listener(status)
  }
}
