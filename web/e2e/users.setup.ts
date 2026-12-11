import { test as setup } from '@playwright/test'
import { signIn, USERS, type UserKey } from './helpers'

/**
 * The directory learns a user at their first sign-in, so on a fresh database nobody can find youssef or karim yet.
 * Sign every seed user in once before the scenarios run.
 */
for (const key of Object.keys(USERS) as UserKey[]) {
  setup(`directory knows ${key}`, async ({ browser }) => {
    const device = await signIn(browser, key)
    await device.context.close()
  })
}
