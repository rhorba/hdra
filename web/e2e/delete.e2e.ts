import { expect, test, type Locator, type Page } from '@playwright/test'
import {
  bubble,
  expectTick,
  networkSwitch,
  openChat,
  send,
  signIn,
  startChat,
  status,
  unique,
  USERS,
  type Device,
} from './helpers'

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

/**
 * The bubble just before `marker`. A deleted message loses its text, so it is found by position: conversations
 * persist between runs, and older tombstones read the same.
 */
function before(page: Page, marker: string): Locator {
  return bubble(page, marker).locator('xpath=preceding-sibling::li[1]')
}

async function expectTombstone(page: Page, text: string, marker: string) {
  await expect(before(page, marker)).toContainText('This message was deleted', { timeout: 15_000 })
  await expect(bubble(page, text)).toHaveCount(0)
}

test('delete for everyone — amina deletes a message; open devices see it live, an offline one by sync', async ({
  browser,
}) => {
  const text = unique('oops wrong chat')
  const marker = unique('after the oops')
  const amina = await open(browser, 'amina')
  let network: Awaited<ReturnType<typeof networkSwitch>> | undefined
  const phone = await open(browser, 'youssef', {
    beforeOpen: async (context) => (network = await networkSwitch(context)),
  })
  const laptop = await open(browser, 'youssef')
  await startChat(amina.page, USERS.youssef.name)

  await send(amina.page, text)
  await send(amina.page, marker)
  await expectTick(amina.page, marker, 'delivered')

  // Both of youssef's devices have the message open before it is deleted.
  for (const device of [phone, laptop]) {
    await openChat(device.page, USERS.amina.name)
    await expect(bubble(device.page, text)).toBeVisible()
  }

  // The phone drops off the network: it can only learn of the delete by sync.
  await network!.off()
  await expect(status(phone.page)).toHaveText('Offline')

  // Amina deletes it, with the confirm step.
  const mine = bubble(amina.page, text)
  await mine.hover()
  await mine.getByRole('button', { name: 'Delete for everyone' }).click()
  await mine
    .getByRole('group', { name: 'Delete for everyone?' })
    .getByRole('button', { name: 'Delete', exact: true })
    .click()

  // Live: amina's own bubble and youssef's open laptop turn into the tombstone; the text is gone.
  await expectTombstone(amina.page, text, marker)
  await expectTombstone(laptop.page, text, marker)
  // The offline phone still shows the message: nothing reached it.
  await expect(bubble(phone.page, text)).toBeVisible()

  // Back online, the phone reconnects and syncs from its cursor: the event and the tombstone arrive.
  await network!.on()
  await expect(status(phone.page)).toHaveText('Online', { timeout: 30_000 })
  await expectTombstone(phone.page, text, marker)
})
