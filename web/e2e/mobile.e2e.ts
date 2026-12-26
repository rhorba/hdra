import { devices, expect, test } from '@playwright/test'
import {
  conversations,
  createGroup,
  messages,
  openPanel,
  send,
  signIn,
  startChat,
  unique,
  USERS,
} from './helpers'

/** UX principle: on narrow screens the list and the conversation are two screens, never side by side. */
test('phone — list and chat take turns, and Back returns to the list', async ({ browser }) => {
  const amina = await signIn(browser, 'amina', { context: devices['Pixel 7'] })
  try {
    const { page } = amina
    await expect(conversations(page)).toBeVisible()
    await expect(page.getByText('Pick a conversation, or start a chat.')).toBeHidden()

    await startChat(page, USERS.youssef.name)
    await expect(conversations(page)).toBeHidden()
    await send(page, unique('from my phone'))

    // Nothing is wider than the screen (no sideways scroll).
    const overflow = await page.evaluate(
      () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
    )
    expect(overflow).toBeLessThanOrEqual(0)

    await page.getByRole('button', { name: 'Back to conversations' }).click()
    await expect(conversations(page)).toBeVisible()
    await expect(messages(page)).toBeHidden()
  } finally {
    await amina.context.close()
  }
})

/** Story 7.1: on a phone the panel takes the place of the chat, and fits the screen. */
test('phone — the group panel replaces the chat and closes back to it', async ({ browser }) => {
  const amina = await signIn(browser, 'amina', { context: devices['Pixel 7'] })
  try {
    const { page } = amina
    const title = unique('Phone group')
    await createGroup(page, title, [USERS.youssef.name, USERS.karim.name])

    const panel = await openPanel(page, title)
    await expect(messages(page)).toBeHidden()
    await expect(panel.getByRole('button', { name: `Remove ${USERS.karim.name}` })).toBeVisible()
    const overflow = await page.evaluate(
      () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
    )
    expect(overflow).toBeLessThanOrEqual(0)

    await panel.getByRole('button', { name: 'Close group info' }).click()
    await expect(messages(page)).toBeVisible()
  } finally {
    await amina.context.close()
  }
})
