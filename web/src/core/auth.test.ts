import type { User } from 'oidc-client-ts'
import { describe, expect, it, vi } from 'vitest'
import { Auth, type OidcManager } from './auth'
import { loadConfig } from './config'

function user(sub: string, token: string, expiresIn: number) {
  return { profile: { sub }, access_token: token, expires_in: expiresIn } as unknown as User
}

function manager(overrides: Partial<OidcManager> = {}) {
  return {
    getUser: vi.fn().mockResolvedValue(null),
    signinRedirect: vi.fn().mockResolvedValue(undefined),
    signinRedirectCallback: vi.fn(),
    signinSilent: vi.fn(),
    signoutRedirect: vi.fn().mockResolvedValue(undefined),
    removeUser: vi.fn().mockResolvedValue(undefined),
    ...overrides,
  } satisfies OidcManager
}

const history = () => ({ replaceState: vi.fn() })

describe('Auth', () => {
  it('finishes the redirect from Keycloak and strips the single-use code from the URL', async () => {
    const signedIn = user('u1', 't1', 300)
    // Like the library: the callback stores the user, so getUser returns it afterwards.
    const m = manager({
      signinRedirectCallback: vi.fn().mockResolvedValue(signedIn),
      getUser: vi.fn().mockResolvedValue(signedIn),
    })
    const h = history()
    const auth = new Auth(m, { href: 'http://localhost:5173/?code=c&state=s#x' }, h)

    expect(await auth.init()).toBe('u1')
    expect(m.signinRedirectCallback).toHaveBeenCalledWith('http://localhost:5173/?code=c&state=s#x')
    expect(h.replaceState).toHaveBeenCalledWith(null, '', '/#x')
    expect(await auth.getAccessToken()).toBe('t1')
  })

  it('a second init (StrictMode mounts twice) shares the first: the code is exchanged once', async () => {
    const m = manager({ signinRedirectCallback: vi.fn().mockResolvedValue(user('u1', 't1', 300)) })
    const auth = new Auth(m, { href: 'http://localhost:5173/?code=c&state=s' }, history())

    expect(await Promise.all([auth.init(), auth.init()])).toEqual(['u1', 'u1'])
    expect(m.signinRedirectCallback).toHaveBeenCalledTimes(1)
  })

  it('strips the code even when the callback fails', async () => {
    const m = manager({ signinRedirectCallback: vi.fn().mockRejectedValue(new Error('state')) })
    const h = history()
    const auth = new Auth(m, { href: 'http://localhost:5173/?code=c&state=s' }, h)

    await expect(auth.init()).rejects.toThrow('state')
    expect(h.replaceState).toHaveBeenCalledWith(null, '', '/')
    expect(auth.userId).toBeNull()
  })

  it('without a redirect, reads the user from memory: null on a fresh page', async () => {
    const auth = new Auth(manager(), { href: 'http://localhost:5173/' }, history())
    expect(await auth.init()).toBeNull()
    expect(await auth.getAccessToken()).toBeNull()
  })

  it('renews a token about to expire once, even for concurrent callers (refresh tokens rotate)', async () => {
    let stored = user('u1', 'old', 10)
    const m = manager({
      getUser: vi.fn(async () => stored),
      signinSilent: vi.fn(async () => {
        stored = user('u1', 'new', 300)
        return stored
      }),
    })
    const auth = new Auth(m, { href: 'http://localhost:5173/' }, history())
    await auth.init()

    const tokens = await Promise.all([auth.getAccessToken(), auth.getAccessToken()])
    expect(tokens).toEqual(['new', 'new'])
    expect(await auth.getAccessToken()).toBe('new')
    expect(m.signinSilent).toHaveBeenCalledTimes(1)
  })

  it('treats a user gone from the store as expired and renews', async () => {
    const m = manager({
      getUser: vi
        .fn()
        .mockResolvedValueOnce(user('u1', 'a', 300))
        .mockResolvedValue(null),
      signinSilent: vi.fn().mockResolvedValue(user('u1', 'b', 300)),
    })
    const auth = new Auth(m, { href: 'http://localhost:5173/' }, history())
    await auth.init()
    expect(await auth.getAccessToken()).toBe('b')
  })

  it('is signed out when renewal fails', async () => {
    const m = manager({
      getUser: vi.fn().mockResolvedValue(user('u1', 'old', 0)),
      signinSilent: vi.fn().mockRejectedValue(new Error('invalid_grant')),
    })
    const auth = new Auth(m, { href: 'http://localhost:5173/' }, history())
    await auth.init()

    expect(await auth.getAccessToken()).toBeNull()
    expect(auth.userId).toBeNull()
    expect(m.removeUser).toHaveBeenCalled()
  })

  it('signs in and out through Keycloak redirects', async () => {
    const m = manager({ getUser: vi.fn().mockResolvedValue(user('u1', 't', 300)) })
    const auth = new Auth(m, { href: 'http://localhost:5173/' }, history())
    await auth.init()

    await auth.signIn()
    expect(m.signinRedirect).toHaveBeenCalled()
    await auth.signOut()
    expect(m.signoutRedirect).toHaveBeenCalled()
    expect(auth.userId).toBeNull()
  })

  it('create() keeps tokens in memory and returns to the app origin', async () => {
    const auth = Auth.create(loadConfig({}, { protocol: 'http:', host: 'localhost:3000' }))
    const settings = (auth as unknown as { manager: { settings: Record<string, unknown> } }).manager
      .settings
    expect(settings.redirect_uri).toBe(`${window.location.origin}/`)
    expect(settings.client_id).toBe('hdra-web')
    expect(settings.automaticSilentRenew).toBe(false)
    expect(String(settings.userStore?.constructor?.name)).toBe('WebStorageStateStore')
    expect(window.localStorage.length).toBe(0)
  })
})
