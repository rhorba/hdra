// k6 WebSocket load test (story 6.4). SOCKETS users in 1:1 pairs, one socket each, RATE messages/s in total.
// Sockets open evenly over RAMP seconds and send from the moment they are in, so the ramp is also the warm-up; only
// messages sent in the HOLD seconds after it are measured. As the web client does, a recipient answers with a
// DELIVERED receipt. A pair always sits in one VU, so every acknowledged message can be matched with its delivery.
import http from 'k6/http'
import exec from 'k6/execution'
import { SharedArray } from 'k6/data'
import { Counter, Trend } from 'k6/metrics'
import { WebSocket } from 'k6/websockets'

const API = __ENV.API || 'http://app:8080'
const SOCKETS = Number(__ENV.SOCKETS || 2000)
const RATE = Number(__ENV.RATE || 1000)
const RAMP = Number(__ENV.RAMP || 120)
const HOLD = Number(__ENV.HOLD || 300)
const DRAIN = 10
const PER_VU = 20
const VUS = SOCKETS / PER_VU
const EVERY_MS = (SOCKETS / RATE) * 1000
if (!Number.isInteger(VUS)) throw new Error(`SOCKETS must be a multiple of ${PER_VU}`)

const tokens = new SharedArray('tokens', () => JSON.parse(open('./.out/tokens.json')))

const ackMs = new Trend('ack_ms', true)
const deliveryMs = new Trend('delivery_ms', true)
const sent = new Counter('sent')
const acked = new Counter('acked')
const lost = new Counter('lost')
const unacked = new Counter('unacked')
const misordered = new Counter('misordered')
const refused = new Counter('refused')
const dropped = new Counter('dropped_sockets')

export const options = {
  scenarios: {
    chat: { executor: 'per-vu-iterations', vus: VUS, iterations: 1, maxDuration: `${RAMP + HOLD + DRAIN + 60}s` },
  },
  setupTimeout: '5m',
  summaryTrendStats: ['min', 'med', 'p(95)', 'p(99)', 'max'],
  thresholds: {
    ack_ms: ['p(99)<200'],
    delivery_ms: ['p(99)<500'],
    acked: [`count>=${Math.floor(RATE * HOLD * 0.99)}`],
    lost: ['count==0'],
    unacked: ['count==0'],
    misordered: ['count==0'],
    refused: ['count==0'],
    dropped_sockets: ['count==0'],
  },
}

const headers = (i) => ({ Authorization: `Bearer ${tokens[i]}`, 'Content-Type': 'application/json' })

function inBatches(requests, accept) {
  const bodies = []
  for (let at = 0; at < requests.length; at += 50) {
    for (const res of http.batch(requests.slice(at, at + 50))) {
      if (!accept.includes(res.status)) exec.test.abort(`setup: ${res.request.method} answered ${res.status}`)
      bodies.push(res)
    }
  }
  return bodies
}

/** One authenticated call puts each user in the directory; then each pair gets its conversation. */
export function setup() {
  if (tokens.length < SOCKETS) exec.test.abort(`${tokens.length} tokens for ${SOCKETS} sockets`)
  const url = `${API}/api/v1/conversations`
  const users = Array.from({ length: SOCKETS }, (_, i) => i)
  inBatches(users.map((i) => ({ method: 'GET', url, params: { headers: headers(i) } })), [200])
  const created = inBatches(
    users.filter((i) => i % 2 === 0).map((i) => ({
      method: 'POST',
      url,
      body: JSON.stringify({ type: 'DIRECT', peerId: `load-${String(i + 1).padStart(5, '0')}` }),
      params: { headers: headers(i) },
    })),
    [200, 201],
  )
  return { conversations: created.map((res) => res.json('id')), start: Date.now() }
}

export default function (data) {
  const holdFrom = data.start + RAMP * 1000
  const holdTo = holdFrom + HOLD * 1000
  const pending = new Map() // clientMsgId -> { at, measured, acked, delivered }
  for (const c of [lost, unacked, misordered, refused, dropped]) c.add(0)

  // A pair starts talking once both are online: a message to an absent peer is left to sync and would count as lost.
  const waiting = new Map() // pair -> the first peer's start
  const whenPairOnline = (pair, start) => {
    const peer = waiting.get(pair)
    if (!peer) return waiting.set(pair, start)
    start()
    setTimeout(peer, EVERY_MS / 2)
  }

  const settle = (id, m) => {
    if (m.acked && m.delivered) pending.delete(id)
  }

  function user(i) {
    const conversationId = data.conversations[Math.floor(i / 2)]
    const ws = new WebSocket(`${API.replace('http', 'ws')}/ws`)
    const timers = []
    let n = 0
    let lastSeq = 0
    let closing = false

    const send = () => {
      const at = Date.now()
      if (at >= holdTo) return
      const measured = at >= holdFrom
      const id = `${i}-${n++}-${data.start}`
      pending.set(id, { at, measured, acked: false, delivered: false })
      if (measured) sent.add(1)
      ws.send(JSON.stringify({
        type: 'send', clientMsgId: id, conversationId, messageType: 'TEXT',
        body: `Message ${n} from user ${i}: about as long as a normal chat line, so sealing and storing it costs what it should.`,
      }))
    }

    ws.onopen = () => {
      ws.send(JSON.stringify({ type: 'auth', accessToken: tokens[i], deviceId: `k6-${i}` }))
    }
    ws.onmessage = (event) => {
      const now = Date.now()
      const frame = JSON.parse(event.data)
      if (frame.type === 'authenticated') {
        timers.push(setInterval(() => ws.send('{"type":"ping"}'), 25000))
        whenPairOnline(Math.floor(i / 2), () => {
          if (!closing && ws.readyState === 1) timers.push(setInterval(send, EVERY_MS))
        })
        return
      }
      if (frame.type === 'error') {
        refused.add(1, { code: frame.code })
        return
      }
      if (frame.type !== 'ack' && frame.type !== 'msg') return
      const m = pending.get(frame.clientMsgId)
      if (frame.type === 'ack') {
        if (!m) return
        m.acked = true
        if (m.measured) {
          acked.add(1)
          ackMs.add(now - m.at)
        }
        settle(frame.clientMsgId, m)
        return
      }
      // At-least-once on the wire, in order per conversation: this socket's seqs must rise.
      if (frame.seq <= lastSeq) misordered.add(1)
      lastSeq = Math.max(lastSeq, frame.seq)
      if (m && !m.delivered) {
        m.delivered = true
        // From the sender's send to the recipient's socket: stricter than the server-side target.
        if (m.measured) deliveryMs.add(now - m.at)
        settle(frame.clientMsgId, m)
      }
      ws.send(JSON.stringify({ type: 'receipt', conversationId, upToSeq: frame.seq, kind: 'DELIVERED' }))
    }
    ws.onerror = (e) => console.error(`socket ${i}: ${e.error}`)
    ws.onclose = (e) => {
      timers.forEach(clearInterval)
      if (!closing) {
        dropped.add(1)
        console.error(`socket ${i} closed: ${e.code}`)
      }
    }
    setTimeout(() => {
      closing = true
      ws.close()
    }, holdTo + DRAIN * 1000 - Date.now())
  }

  for (let k = 0; k < PER_VU; k++) {
    const i = (exec.vu.idInTest - 1) * PER_VU + k
    // Spread over the ramp by pair, not by VU, so sockets open and messages leave at an even pace.
    const slot = (Math.floor(k / 2) * VUS + exec.vu.idInTest - 1) / (SOCKETS / 2)
    setTimeout(() => user(i), Math.max(0, data.start + slot * RAMP * 1000 - Date.now()))
  }
  setTimeout(() => {
    for (const m of pending.values()) {
      if (!m.acked) unacked.add(1)
      else if (!m.delivered) lost.add(1)
    }
  }, holdTo + DRAIN * 1000 - 500 - Date.now())
}
