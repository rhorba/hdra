import { describe, expect, it } from 'vitest'
import { loadConfig } from './config'

describe('loadConfig', () => {
  it('falls back to the local compose values and the page host for the socket', () => {
    const config = loadConfig({}, { protocol: 'http:', host: 'localhost:5173' })
    expect(config).toEqual({
      oidcAuthority: 'http://localhost:8181/realms/hdra',
      oidcClientId: 'hdra-web',
      apiUrl: '',
      wsUrl: 'ws://localhost:5173/ws',
    })
  })

  it('uses wss behind https and takes every value from the environment when set', () => {
    expect(loadConfig({}, { protocol: 'https:', host: 'hdra.example' }).wsUrl).toBe(
      'wss://hdra.example/ws',
    )
    const config = loadConfig(
      {
        VITE_OIDC_AUTHORITY: 'https://id.example/realms/hdra',
        VITE_OIDC_CLIENT_ID: 'web',
        VITE_API_URL: 'https://api.example',
        VITE_WS_URL: 'wss://api.example/ws',
      },
      { protocol: 'https:', host: 'hdra.example' },
    )
    expect(config).toEqual({
      oidcAuthority: 'https://id.example/realms/hdra',
      oidcClientId: 'web',
      apiUrl: 'https://api.example',
      wsUrl: 'wss://api.example/ws',
    })
  })
})
