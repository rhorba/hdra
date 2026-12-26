import { expect, test } from '@playwright/test'
import {
  conversations,
  createGroup,
  messages,
  openChat,
  openPanel,
  reload,
  send,
  signIn,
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

/** The send limit (application.yml rate-limits.send): a burst of 20, then 2 a second. */
const SEND_BURST = 20
const SEND_GAP_MS = 600

/**
 * Story 5.2, UX journey 5, on the offline echo provider (CI runs the stack with AI_PROVIDER=echo): the admin turns the
 * ai-summary flag on for everyone, amina opts a new group in through the switch in its panel, youssef comes back to 31 unread and
 * gets the summary card.
 */
test('catch-up — an opted-in group with 31 unread offers a summary labelled AI', async ({
  browser,
}) => {
  test.setTimeout(150_000)
  const title = unique('Summary group')

  // There is no flag screen: the platform admin flips it through the API. It is left on for the shared stack on
  // purpose: repeating the PUT is harmless, and no other spec depends on the flag (its pill needs an opted-in group
  // with more than 30 unread, which only this spec makes).
  const admin = await open(browser, 'admin')
  // The app's own first API call carries the token the admin call reuses.
  await expect
    .poll(() => {
      try {
        return admin.token() !== ''
      } catch {
        return false
      }
    })
    .toBe(true)
  const flag = await admin.page.request.put('/api/v1/admin/flags/ai-summary', {
    headers: { authorization: admin.token() },
    data: { enabled: true, percent: 100, allowUsers: [] },
  })
  expect(flag.ok()).toBeTruthy()

  const amina = await open(browser, 'amina')
  const youssef = await open(browser, 'youssef')
  await createGroup(amina.page, title, [USERS.youssef.name])
  await openPanel(amina.page, title)

  // amina (the group's admin) turns summaries on; the dialog says where the text goes.
  const toggle = amina.page.getByRole('switch', { name: 'AI summaries' })
  await expect(toggle).toHaveAttribute('aria-checked', 'false')
  await toggle.click()
  const dialog = amina.page.getByRole('dialog', { name: 'Turn on AI summaries' })
  await expect(dialog).toContainText(
    'Message text from this group will be sent to the AI provider to make summaries. Turn on?',
  )
  await dialog.getByRole('button', { name: 'Turn on' }).click()
  await expect(toggle).toHaveAttribute('aria-checked', 'true')
  await expect(amina.page.getByText('AI summaries on')).toBeVisible()

  // youssef learns the setting on his next connect; a member gets the badge, not the switch.
  await reload(youssef)
  await openChat(youssef.page, title)
  await expect(youssef.page.getByText('AI summaries on')).toBeVisible()
  await openPanel(youssef.page, title)
  await expect(youssef.page.getByRole('switch')).toHaveCount(0)
  // Leave the chat (a reload opens none), so what amina sends next stays unread.
  await reload(youssef)

  for (let i = 1; i <= 31; i++) {
    // The period ends each text, so no message is a prefix of another (bubble times like "02:43" follow the text).
    await send(amina.page, `${title} #${i}.`)
    if (i >= SEND_BURST) await amina.page.waitForTimeout(SEND_GAP_MS)
  }
  const row = conversations(youssef.page).getByRole('button', { name: new RegExp(title) })
  await expect(row).toContainText('31 unread', { timeout: 30_000 })

  await openChat(youssef.page, title)
  await expect(messages(youssef.page).getByText(`${title} #31.`)).toBeVisible()
  const pill = youssef.page.getByRole('button', { name: /Summarise 31 unread/ })
  await expect(pill).toBeVisible()
  await pill.click()

  const card = youssef.page.getByRole('region', { name: 'AI summary' })
  await expect(card.getByText('AI', { exact: true })).toBeVisible()
  await expect(card).toContainText('Echo summary of 31', { timeout: 20_000 })
  await expect(card).toContainText('Based on 31 messages')

  // Dismissed for this open: card and pill both go.
  await card.getByRole('button', { name: 'Dismiss summary' }).click()
  await expect(card).toHaveCount(0)
  await expect(pill).toHaveCount(0)
})
