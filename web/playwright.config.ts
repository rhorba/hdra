import { defineConfig, devices } from '@playwright/test'

/**
 * Story 3.4 (test strategy: E2E): real Keycloak, API and Vite, one browser context per user or device.
 * Needs the compose stack and an API on HDRA_API_TARGET (default http://localhost:8080).
 * E2E_VIDEO=on (and CI) records a video per device per test, see signIn in e2e/helpers.ts (CTS rule 9).
 */
export default defineConfig({
  testDir: './e2e',
  testMatch: '**/*.e2e.ts',
  // Tests share the seed Keycloak users and their conversations, so they run one at a time.
  workers: 1,
  fullyParallel: false,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 1 : 0,
  timeout: 60_000,
  expect: { timeout: 10_000 },
  reporter: process.env.CI ? [['list'], ['html', { open: 'never' }]] : 'list',
  use: {
    baseURL: 'http://localhost:5173',
    trace: 'retain-on-failure',
  },
  projects: [
    { name: 'users', testMatch: '**/users.setup.ts' },
    {
      name: 'desktop',
      dependencies: ['users'],
      use: { ...devices['Desktop Chrome'] },
      testIgnore: '**/mobile.e2e.ts',
    },
    {
      name: 'phone',
      dependencies: ['users'],
      // Chromium with a Pixel 7 viewport and touch; only the layout scenario runs here.
      use: { ...devices['Pixel 7'] },
      testMatch: '**/mobile.e2e.ts',
    },
  ],
  webServer: {
    command: 'npm run dev -- --port 5173 --strictPort',
    url: 'http://localhost:5173',
    reuseExistingServer: !process.env.CI,
    timeout: 60_000,
  },
})
