import { expect, test, type BrowserContext } from '@playwright/test'
import {
  bubble,
  conversations,
  createGroup,
  messages,
  openChat,
  openPanel,
  pickPerson,
  pinSocket,
  send,
  signIn,
  unique,
  USERS,
  type Device,
  type UserKey,
} from './helpers'

/**
 * Story 7.1, UX journey 4: groups made and managed in the app. With both replicas' ports in the environment (as in CI)
 * amina's socket is on one and everyone else's on the other, so what the others see live has crossed Redis.
 */
const NODE_A = process.env.HDRA_API_TARGET
const NODE_B = process.env.HDRA_API_TARGET_2

let devices: Device[] = []
test.afterEach(async () => {
  await Promise.all(devices.map((d) => d.context.close()))
  devices = []
})

async function open(browser: Parameters<typeof signIn>[0], key: UserKey): Promise<Device> {
  const node = key === 'amina' ? NODE_A : NODE_B
  const pinned = NODE_A && NODE_B && node
  const device = await signIn(browser, key, {
    ...(pinned && { beforeOpen: (context: BrowserContext) => pinSocket(context, node, []) }),
  })
  devices.push(device)
  return device
}

test('groups — created in the app; members come and go live', async ({ browser }) => {
  const title = unique('Tajine club')
  const amina = await open(browser, 'amina')
  const youssef = await open(browser, 'youssef')
  const row = conversations(youssef.page).getByRole('button', { name: new RegExp(title) })

  // Given youssef is online, when amina creates the group, then it appears for him with no reload and no message.
  await createGroup(amina.page, title, [USERS.youssef.name, USERS.karim.name])
  await expect(row).toBeVisible()
  await openChat(youssef.page, title)
  const first = `${title} first`
  await send(amina.page, first)
  await expect(bubble(youssef.page, first)).toBeVisible()

  // When she removes him while he has it open, then his chat closes and says why.
  const panel = await openPanel(amina.page, title)
  await panel.getByRole('button', { name: `Remove ${USERS.youssef.name}` }).click()
  await amina.page
    .getByRole('dialog', { name: `Remove ${USERS.youssef.name}?` })
    .getByRole('button', { name: 'Remove' })
    .click()
  await expect(youssef.page.getByText(`You are no longer in “${title}”.`)).toBeVisible()
  await expect(messages(youssef.page)).toHaveCount(0)
  await expect(row).toHaveCount(0)
  await expect(panel.getByText('2 members')).toBeVisible()

  // When she adds him back, then the group is his again and he can read what she sends.
  await panel.getByRole('button', { name: 'Add people' }).click()
  const dialog = amina.page.getByRole('dialog', { name: 'Add people' })
  await pickPerson(dialog, USERS.youssef.name)
  await dialog.getByRole('button', { name: 'Add', exact: true }).click()
  await expect(panel.getByText('3 members')).toBeVisible()
  await expect(row).toBeVisible()
  await openChat(youssef.page, title)
  const second = `${title} second`
  await send(amina.page, second)
  await expect(bubble(youssef.page, second)).toBeVisible()
})

test('groups — the only admin hands over and leaves', async ({ browser }) => {
  const title = unique('Handover')
  const amina = await open(browser, 'amina')
  const youssef = await open(browser, 'youssef')
  await createGroup(amina.page, title, [USERS.youssef.name, USERS.karim.name])
  await openChat(youssef.page, title)
  const his = await openPanel(youssef.page, title)
  await expect(his.getByRole('button', { name: 'Leave group' })).toBeVisible()
  await expect(his.getByRole('button', { name: 'Add people' })).toHaveCount(0)

  const hers = await openPanel(amina.page, title)
  await expect(hers.getByText('Make someone else an admin before you leave.')).toBeVisible()
  await hers.getByRole('button', { name: `Make ${USERS.youssef.name} an admin` }).click()
  await amina.page
    .getByRole('dialog', { name: `Make ${USERS.youssef.name} an admin?` })
    .getByRole('button', { name: 'Make admin' })
    .click()

  // Youssef's open panel turns into an admin's.
  await expect(his.getByRole('button', { name: 'Add people' })).toBeVisible()

  await hers.getByRole('button', { name: 'Leave group' }).click()
  await amina.page
    .getByRole('dialog', { name: `Leave ${title}?` })
    .getByRole('button', { name: 'Leave' })
    .click()
  await expect(
    conversations(amina.page).getByRole('button', { name: new RegExp(title) }),
  ).toHaveCount(0)
  await expect(amina.page.getByText(/You are no longer in/)).toHaveCount(0)
  await expect(his.getByText('2 members')).toBeVisible()
})
