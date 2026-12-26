import { expect, test } from '@playwright/test'
import {
  bubble,
  expectTick,
  pinSocket,
  send,
  signIn,
  startChat,
  unique,
  USERS,
  type Device,
} from './helpers'

/**
 * Story 6.5 (PRD §2, cross-node delivery): two API replicas, one user's socket on each. A replica only holds its own
 * sockets, so a live message between the two can only have crossed Kafka and Redis.
 * Needs `docker compose --profile app up -d --scale app=2` and both replicas' host ports in the environment.
 */
const NODE_A = process.env.HDRA_API_TARGET
const NODE_B = process.env.HDRA_API_TARGET_2

let devices: Device[] = []
test.afterEach(async () => {
  await Promise.all(devices.map((d) => d.context.close()))
  devices = []
})

test('cross-node — amina on replica A and youssef on replica B chat live', async ({ browser }) => {
  // In CI a missing replica is a failure, not a skip: this is the only browser proof of cross-node delivery.
  test.skip(!process.env.CI && (!NODE_A || !NODE_B), 'needs HDRA_API_TARGET and HDRA_API_TARGET_2')
  expect(NODE_A, 'HDRA_API_TARGET').toBeTruthy()
  expect(NODE_B, 'HDRA_API_TARGET_2').toBeTruthy()
  expect(NODE_B).not.toBe(NODE_A)

  const aminaSockets: string[] = []
  const youssefSockets: string[] = []
  const amina = await signIn(browser, 'amina', {
    beforeOpen: (context) => pinSocket(context, NODE_A!, aminaSockets),
  })
  devices.push(amina)
  const youssef = await signIn(browser, 'youssef', {
    beforeOpen: (context) => pinSocket(context, NODE_B!, youssefSockets),
  })
  devices.push(youssef)

  // Given both have the chat open, when amina sends through A, then youssef sees it live through B.
  await startChat(amina.page, USERS.youssef.name)
  await startChat(youssef.page, USERS.amina.name)
  const text = unique('salam from replica A')
  await send(amina.page, text)
  await expect(bubble(youssef.page, text)).toBeVisible()

  // And his read receipt crosses back from B to A.
  await expectTick(amina.page, text, 'read')

  // And so does his reply.
  const reply = unique('labas from replica B')
  await send(youssef.page, reply)
  await expect(bubble(amina.page, reply)).toBeVisible()
  await expectTick(youssef.page, reply, 'read')

  // Every socket the two apps opened went to its own replica, reconnects included.
  expect([...new Set(aminaSockets)]).toEqual([new URL(NODE_A!).host])
  expect([...new Set(youssefSockets)]).toEqual([new URL(NODE_B!).host])
})
