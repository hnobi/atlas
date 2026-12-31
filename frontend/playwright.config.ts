import { defineConfig } from '@playwright/test'

/** Runs against the packaged jar, a real PostgreSQL and a development sign-in server. Needs Docker and Chrome. */
export default defineConfig({
  testDir: 'e2e',
  globalSetup: './e2e/stack.ts',
  workers: 1,
  timeout: 30_000,
  reporter: process.env.CI ? [['list'], ['github']] : 'list', // On GitHub, failures are shown on the page of the run.
  use: { channel: 'chrome', viewport: { width: 1440, height: 900 }, trace: 'retain-on-failure', actionTimeout: 10_000 },
})
