/** Story 3.2: client settings from Vite env (web/.env.example), with the local compose defaults. */
export interface ClientConfig {
  oidcAuthority: string
  oidcClientId: string
  /** REST base; empty means the page's own origin (dev proxy or the same ingress). */
  apiUrl: string
  wsUrl: string
}

export function loadConfig(
  env: Record<string, string | undefined> = import.meta.env,
  location: Pick<Location, 'protocol' | 'host'> = window.location,
): ClientConfig {
  const scheme = location.protocol === 'https:' ? 'wss' : 'ws'
  return {
    oidcAuthority: env.VITE_OIDC_AUTHORITY || 'http://localhost:8181/realms/hdra',
    oidcClientId: env.VITE_OIDC_CLIENT_ID || 'hdra-web',
    apiUrl: env.VITE_API_URL || '',
    wsUrl: env.VITE_WS_URL || `${scheme}://${location.host}/ws`,
  }
}
