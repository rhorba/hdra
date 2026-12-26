import {
  expect,
  test,
  type Browser,
  type BrowserContext,
  type Locator,
  type Page,
  type WebSocketRoute,
} from '@playwright/test'

/** Realm seed users (deploy/keycloak/realm-hdra.json): password = the local part of the login. */
export const USERS = {
  amina: { login: 'amina@hdra.local', password: 'amina', name: 'Amina Test' },
  youssef: { login: 'youssef@hdra.local', password: 'youssef', name: 'Youssef Test' },
  karim: { login: 'karim@hdra.local', password: 'karim', name: 'Karim Test' },
  /** Realm role platform-admin: flips feature flags through the admin API (story 5.2). */
  admin: { login: 'admin@hdra.local', password: 'admin', name: 'Admin Test' },
} as const

export type UserKey = keyof typeof USERS
export type Tick = 'pending' | 'sent' | 'delivered' | 'read'

/** One signed-in browser context: a user on one device (its own IndexedDB, socket and device id). */
export interface Device {
  context: BrowserContext
  page: Page
  user: (typeof USERS)[UserKey]
  /** The latest bearer token the app sent, for API calls the UI has no screen for (feature flags). */
  token(): string
}

/** A text no earlier run has sent: conversations persist in Mongo between runs. */
export function unique(label: string): string {
  return `${label} ${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 6)}`
}

/** Numbers each device's video folder: a user can have two devices in one test. */
let devicesOpened = 0

/** Signs in through the real Keycloak page and waits for the socket to be online. */
export async function signIn(
  browser: Browser,
  key: UserKey,
  options: {
    context?: Parameters<Browser['newContext']>[0]
    /** Runs on the new context before the page opens, e.g. networkSwitch. */
    beforeOpen?: (context: BrowserContext) => Promise<unknown>
  } = {},
): Promise<Device> {
  const user = USERS[key]
  // config `video` covers fixture contexts only; these are opened by hand, one per user or device.
  const record = process.env.E2E_VIDEO === 'on' || !!process.env.CI
  const context = await browser.newContext({
    ...options.context,
    ...(record && {
      recordVideo: {
        dir: test.info().outputPath(`video-${++devicesOpened}-${key}`),
        // Playwright's default shrinks the page to 800 px; keep the text readable.
        size: test.info().project.use.viewport ?? { width: 1280, height: 720 },
      },
    }),
  })
  await options.beforeOpen?.(context)
  const page = await context.newPage()
  let bearer = ''
  page.on('request', (request) => {
    const auth = request.headers()['authorization']
    if (auth?.startsWith('Bearer ') && request.url().includes('/api/')) bearer = auth
  })

  await page.goto('/')
  await page.getByRole('button', { name: 'Sign in' }).click()
  await page.locator('#username').fill(user.login)
  await page.locator('#password').fill(user.password)
  await page.locator('#kc-login').click()
  await expect(status(page)).toHaveText('Online', { timeout: 20_000 })

  return {
    context,
    page,
    user,
    token: () => {
      if (!bearer) throw new Error(`${key} has made no API call yet`)
      return bearer
    },
  }
}

/**
 * A network switch for one device. Chromium's offline mode stops new requests but leaves an open WebSocket alone,
 * so the socket is routed through Playwright: going offline also closes it (1001, like a dropped network) and
 * refuses reconnects until the switch is back on. Call before the device signs in.
 */
export async function networkSwitch(context: BrowserContext) {
  let offline = false
  const open = new Set<WebSocketRoute>()
  await context.routeWebSocket(/\/ws(\?|$)/, (ws) => {
    if (offline) {
      void ws.close({ code: 1001, reason: 'offline' })
      return
    }
    ws.connectToServer()
    open.add(ws)
    ws.onClose(() => open.delete(ws))
  })
  return {
    async off() {
      offline = true
      await context.setOffline(true)
      await Promise.all([...open].map((ws) => ws.close({ code: 1001, reason: 'offline' })))
      open.clear()
    },
    async on() {
      offline = false
      await context.setOffline(false)
    },
  }
}

/**
 * Reloads the page. Tokens live in memory only (security doc §3), so the app comes back signed out and signs in
 * again through Keycloak's SSO session, with no password prompt.
 */
export async function reload(device: Device): Promise<void> {
  await device.page.reload()
  const signInButton = device.page.getByRole('button', { name: 'Sign in' })
  await expect(signInButton.or(status(device.page))).toBeVisible()
  if (await signInButton.isVisible()) await signInButton.click()
  await expect(status(device.page)).toHaveText('Online', { timeout: 20_000 })
}

export function status(page: Page): Locator {
  return page.getByRole('banner').getByRole('status')
}

export function conversations(page: Page): Locator {
  return page.getByRole('navigation', { name: 'Conversations' })
}

export function messages(page: Page): Locator {
  return page.getByRole('log', { name: 'Messages' })
}

/** Starts (or reopens) the direct chat with `name` through the "Start a chat" dialog. */
export async function startChat(page: Page, name: string): Promise<void> {
  await conversations(page).getByRole('button', { name: 'Start a chat' }).click()
  const dialog = page.getByRole('dialog', { name: 'Start a chat' })
  await dialog.getByLabel('Search people by name').fill(name.split(' ')[0])
  await dialog.getByRole('button', { name }).click()
  await expect(page.getByRole('heading', { level: 2, name })).toBeVisible()
}

/** Opens an existing conversation from the list by its title. */
export async function openChat(page: Page, title: string): Promise<void> {
  await conversations(page)
    .getByRole('button', { name: new RegExp(escape(title)) })
    .click()
  await expect(page.getByRole('heading', { level: 2, name: title })).toBeVisible()
}

export async function send(page: Page, text: string): Promise<void> {
  await page.getByRole('textbox', { name: 'Message' }).fill(text)
  await page.getByRole('textbox', { name: 'Message' }).press('Enter')
  await expect(bubble(page, text)).toBeVisible()
}

/** The message bubble holding `text`. */
export function bubble(page: Page, text: string): Locator {
  return messages(page).getByRole('listitem').filter({ hasText: text })
}

/** Waits until the tick on my message `text` reads `tick`. */
export async function expectTick(page: Page, text: string, tick: Tick): Promise<void> {
  await expect(bubble(page, text).locator('[data-tick]')).toHaveAttribute('data-tick', tick, {
    timeout: 15_000,
  })
}

/** Creates a group in the app, from the "Start a chat" dialog; it opens. */
export async function createGroup(page: Page, title: string, memberNames: string[]) {
  await conversations(page).getByRole('button', { name: 'Start a chat' }).click()
  await page.getByRole('button', { name: 'New group' }).click()
  const dialog = page.getByRole('dialog', { name: 'New group' })
  await dialog.getByLabel('Group name').fill(title)
  for (const name of memberNames) await pickPerson(dialog, name)
  await dialog.getByRole('button', { name: 'Create group' }).click()
  await expect(page.getByRole('heading', { level: 2, name: title })).toBeVisible()
}

/** Searches for `name` in a people picker and picks them. */
export async function pickPerson(dialog: Locator, name: string) {
  await dialog.getByLabel('Search people by name').fill(name.split(' ')[0])
  await dialog.getByRole('list', { name: 'Results' }).getByRole('button', { name }).click()
}

/** Opens the open group's info panel from its title. */
export async function openPanel(page: Page, title: string): Promise<Locator> {
  await page.getByRole('heading', { level: 2, name: title }).getByRole('button').click()
  const panel = page.getByRole('complementary', { name: 'Group info' })
  await expect(panel).toBeVisible()
  return panel
}

/** Opens the app's socket straight to `node`, through the runtime config, and records the sockets really opened. */
export async function pinSocket(context: BrowserContext, node: string, opened: string[]) {
  const wsUrl = `${node.replace(/^http/, 'ws')}/ws`
  await context.route('**/config.js', (route) =>
    route.fulfill({
      contentType: 'text/javascript',
      body: `window.__HDRA_CONFIG__ = ${JSON.stringify({ wsUrl })}`,
    }),
  )
  context.on('page', (page) =>
    page.on('websocket', (ws) => {
      if (new URL(ws.url()).pathname === '/ws') opened.push(new URL(ws.url()).host)
    }),
  )
}

function escape(text: string): string {
  return text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}
