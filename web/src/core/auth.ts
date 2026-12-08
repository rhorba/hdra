import { InMemoryWebStorage, UserManager, WebStorageStateStore, type User } from 'oidc-client-ts'
import type { ClientConfig } from './config'

/** What the socket and REST calls need: a token that is valid now, or null when signed out. */
export interface TokenSource {
  getAccessToken(): Promise<string | null>
}

/** The parts of oidc-client-ts's UserManager this module uses, so tests can stand in for it. */
export type OidcManager = Pick<
  UserManager,
  | 'getUser'
  | 'signinRedirect'
  | 'signinRedirectCallback'
  | 'signinSilent'
  | 'signoutRedirect'
  | 'removeUser'
>

/**
 * Story 3.2, security doc §3: Keycloak code flow with PKCE, tokens in memory only (never localStorage). A reload
 * therefore signs in again through Keycloak's SSO session, which is a redirect without a password prompt.
 */
export class Auth implements TokenSource {
  private user: User | null = null
  private renewal: Promise<User | null> | null = null
  private initializing: Promise<string | null> | null = null
  private readonly manager: OidcManager
  private readonly location: Pick<Location, 'href'>
  private readonly history: Pick<History, 'replaceState'>

  constructor(
    manager: OidcManager,
    location: Pick<Location, 'href'> = window.location,
    history: Pick<History, 'replaceState'> = window.history,
  ) {
    this.manager = manager
    this.location = location
    this.history = history
  }

  static create(config: ClientConfig): Auth {
    const origin = window.location.origin
    return new Auth(
      new UserManager({
        authority: config.oidcAuthority,
        client_id: config.oidcClientId,
        redirect_uri: `${origin}/`,
        post_logout_redirect_uri: `${origin}/`,
        scope: 'openid',
        userStore: new WebStorageStateStore({ store: new InMemoryWebStorage() }),
        // Renewal happens on demand in getAccessToken, one at a time: Keycloak rotates refresh tokens
        // (realm: refreshTokenMaxReuse 0), so a second, concurrent renewal would spend a used token and sign out.
        automaticSilentRenew: false,
      }),
    )
  }

  /**
   * Finishes a redirect back from Keycloak if the URL carries one; returns the signed-in user id or null. Repeat
   * calls share the first: the code is single-use, and React StrictMode mounts effects twice in dev (3.2 review).
   */
  init(): Promise<string | null> {
    this.initializing ??= this.finishSignIn()
    return this.initializing
  }

  private async finishSignIn(): Promise<string | null> {
    const url = new URL(this.location.href)
    if (url.searchParams.has('code') && url.searchParams.has('state')) {
      try {
        this.user = await this.manager.signinRedirectCallback(url.href)
      } finally {
        // The code is single-use: keep it out of the address bar and history either way.
        url.search = ''
        this.history.replaceState(null, '', url.pathname + url.hash)
      }
    } else {
      this.user = await this.manager.getUser()
    }
    return this.userId
  }

  get userId(): string | null {
    return this.user?.profile.sub ?? null
  }

  signIn(): Promise<void> {
    return this.manager.signinRedirect()
  }

  async signOut(): Promise<void> {
    this.user = null
    await this.manager.signoutRedirect()
  }

  /**
   * A token valid for at least 30 s more, renewing with the refresh token if needed; null once that fails. Callers
   * that ask during a renewal share it.
   */
  async getAccessToken(): Promise<string | null> {
    if (!this.user) return null
    const current = await this.manager.getUser()
    if (current && (current.expires_in ?? 0) > 30) {
      this.user = current
      return current.access_token
    }
    this.renewal ??= this.renew().finally(() => {
      this.renewal = null
    })
    return (await this.renewal)?.access_token ?? null
  }

  private async renew(): Promise<User | null> {
    try {
      this.user = await this.manager.signinSilent()
    } catch {
      this.user = null
      await this.manager.removeUser()
    }
    return this.user
  }
}
