/**
 * Story 3.2: client settings from Vite env (web/.env.example), with the local compose defaults. Story 6.1: the web
 * image writes `/config.js` at container start (`window.__HDRA_CONFIG__`), so one image serves any environment; a
 * non-empty value there wins over the build-time env.
 */
export interface ClientConfig {
  oidcAuthority: string
  oidcClientId: string
  /** REST base; empty means the page's own origin (dev proxy or the same ingress). */
  apiUrl: string
  wsUrl: string
}

export type RuntimeConfig = Partial<Record<keyof ClientConfig, string>>

declare global {
  interface Window {
    __HDRA_CONFIG__?: RuntimeConfig
  }
}

export function loadConfig(
  env: Record<string, string | undefined> = import.meta.env,
  location: Pick<Location, 'protocol' | 'host'> = window.location,
  runtime: RuntimeConfig = window.__HDRA_CONFIG__ ?? {},
): ClientConfig {
  const scheme = location.protocol === 'https:' ? 'wss' : 'ws'
  return {
    oidcAuthority:
      runtime.oidcAuthority || env.VITE_OIDC_AUTHORITY || 'http://localhost:8181/realms/hdra',
    oidcClientId: runtime.oidcClientId || env.VITE_OIDC_CLIENT_ID || 'hdra-web',
    apiUrl: runtime.apiUrl || env.VITE_API_URL || '',
    wsUrl: runtime.wsUrl || env.VITE_WS_URL || `${scheme}://${location.host}/ws`,
  }
}
