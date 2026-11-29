import { defineConfig, devices } from '@playwright/test'

export default defineConfig({
  testDir: './e2e',
  timeout: 45000,
  expect: { timeout: 12000 },
  workers: 1,
  reporter: 'list',
  use: {
    ...devices['Desktop Chrome'],
    baseURL: process.env.DISPATCH_E2E_URL ?? 'http://127.0.0.1:8080',
    launchOptions: process.env.DISPATCH_CHROMIUM_PATH ? { executablePath: process.env.DISPATCH_CHROMIUM_PATH } : {},
    trace: process.env.CI ? 'off' : 'retain-on-failure',
    screenshot: process.env.CI ? 'off' : 'only-on-failure',
  },
})
