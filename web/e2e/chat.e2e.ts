import { expect, test } from '@playwright/test'
import {
  bubble,
  createGroup,
  expectTick,
  networkSwitch,
  openChat,
  reload,
  send,
  signIn,
  startChat,
  status,
  unique,
  USERS,
  type Device,
} from './helpers'

/** Every device a test opens, closed after it whatever the outcome (a lingering socket skews the next ticks). */
let devices: Device[] = []
test.afterEach(async () => {
  await Promise.all(devices.map((d) => d.context.close()))
  devices = []
})

async function open(...args: Parameters<typeof signIn>): Promise<Device> {
  const device = await signIn(...args)
  devices.push(device)
  return device
}

test('1:1 — a message goes sent → delivered → read as the peer comes online and looks', async ({
  browser,
}) => {
  const text = unique('salam')
  const amina = await open(browser, 'amina')
  await startChat(amina.page, USERS.youssef.name)

  // Given youssef has no device online, when amina sends, then the server has it (one tick) and no more.
  await send(amina.page, text)
  await expectTick(amina.page, text, 'sent')

  // When youssef comes online, his device takes it (delivered) without opening the chat.
  const youssef = await open(browser, 'youssef')
  await expectTick(amina.page, text, 'delivered')

  // When he opens the chat, he sees it and amina's ticks turn read.
  await openChat(youssef.page, USERS.amina.name)
  await expect(bubble(youssef.page, text)).toBeVisible()
  await expectTick(amina.page, text, 'read')

  // And his reply reaches amina live.
  const reply = unique('wa alaykum salam')
  await send(youssef.page, reply)
  await expect(bubble(amina.page, reply)).toBeVisible()
})

test('second device — both of youssef’s devices get the message, and a read on one counts', async ({
  browser,
}) => {
  const text = unique('two devices')
  const amina = await open(browser, 'amina')
  const phone = await open(browser, 'youssef')
  const laptop = await open(browser, 'youssef')
  await startChat(amina.page, USERS.youssef.name)

  await send(amina.page, text)
  await expectTick(amina.page, text, 'delivered')

  // Reading on the phone alone turns amina's ticks read: receipts are per user, not per device.
  await openChat(phone.page, USERS.amina.name)
  await expect(bubble(phone.page, text)).toBeVisible()
  await expectTick(amina.page, text, 'read')

  // The laptop sees the same conversation, and after a reload (re-sync from the server) the message is still there.
  await openChat(laptop.page, USERS.amina.name)
  await expect(bubble(laptop.page, text)).toBeVisible()
  await reload(laptop)
  await openChat(laptop.page, USERS.amina.name)
  await expect(bubble(laptop.page, text)).toBeVisible()
})

test('offline → online — a message sent offline waits, then goes out on reconnect', async ({
  browser,
}) => {
  const text = unique('from the tunnel')
  let network: Awaited<ReturnType<typeof networkSwitch>> | undefined
  const amina = await open(browser, 'amina', {
    beforeOpen: async (context) => (network = await networkSwitch(context)),
  })
  const youssef = await open(browser, 'youssef')
  await startChat(amina.page, USERS.youssef.name)

  // Given amina loses the network, when she sends, then the banner shows and the message waits (clock).
  await network!.off()
  await expect(status(amina.page)).toHaveText('Offline')
  await expect(amina.page.getByText("Offline, messages will send when you're back")).toBeVisible()
  await send(amina.page, text)
  await expectTick(amina.page, text, 'pending')
  await amina.page.waitForTimeout(1_000)
  await expectTick(amina.page, text, 'pending')

  // When the network is back, the socket reconnects, the outbox drains, and youssef gets it.
  await network!.on()
  await expect(status(amina.page)).toHaveText('Online', { timeout: 30_000 })
  await expectTick(amina.page, text, 'delivered')
  await openChat(youssef.page, USERS.amina.name)
  await expect(bubble(youssef.page, text)).toBeVisible()
  await expectTick(amina.page, text, 'read')
})

test('group — read only once every other member has read', async ({ browser }) => {
  const title = unique('Ftour')
  const text = unique('who brings the msemen?')
  // Karim signs in first so the directory knows him.
  const karim = await open(browser, 'karim')
  const youssef = await open(browser, 'youssef')
  const amina = await open(browser, 'amina')

  await createGroup(amina, title, [USERS.youssef.name, USERS.karim.name])
  // The group was made outside the app, so amina's device learns it from the server on its next sync.
  await reload(amina)
  await openChat(amina.page, title)
  await send(amina.page, text)
  await expectTick(amina.page, text, 'delivered')

  // One of two readers is not enough.
  await openChat(youssef.page, title)
  await expect(bubble(youssef.page, text)).toBeVisible()
  await expect(bubble(youssef.page, text)).toContainText(USERS.amina.name)
  // A negative check needs time for youssef's READ to land; a later blue tick would be the bug.
  await amina.page.waitForTimeout(2_000)
  await expectTick(amina.page, text, 'delivered')

  // The second reader turns it read.
  await openChat(karim.page, title)
  await expect(bubble(karim.page, text)).toBeVisible()
  await expectTick(amina.page, text, 'read')
})
