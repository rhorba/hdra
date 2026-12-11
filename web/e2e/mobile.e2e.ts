import { devices, expect, test } from '@playwright/test'
import { conversations, messages, send, signIn, startChat, unique, USERS } from './helpers'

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
