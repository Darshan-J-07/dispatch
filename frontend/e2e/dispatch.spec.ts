import { expect, test, type Page } from '@playwright/test'
import { mkdir } from 'node:fs/promises'
import { resolve } from 'node:path'
import { randomUUID } from 'node:crypto'

const password = process.env.ADMIN_PASSWORD
const viewer = process.env.VIEWER_PASSWORD
const screenshotFolder = process.env.DISPATCH_SCREENSHOTS
const run = randomUUID().slice(0, 7)

async function signIn(page: Page, username: string, credential: string | undefined) {
  if (!credential) throw new Error(`Set the ${username} fixture password in the environment`)
  await page.goto('/')
  await page.getByLabel('Username').fill(username)
  await page.getByLabel('Password', { exact: true }).fill(credential)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Overview' })).toBeVisible()
}

async function submit(page: Page, title: string, payload: object, attempts = 3, timeout = 30000) {
  await page.goto('/jobs/new')
  await page.getByLabel('Job name').fill(title)
  await page.getByLabel('Payload').fill(JSON.stringify(payload, null, 2))
  await page.getByLabel('Maximum attempts').fill(String(attempts))
  await page.getByLabel('Timeout (ms)').fill(String(timeout))
  await page.getByRole('button', { name: 'Submit job', exact: true }).click()
  await expect(page.getByRole('heading', { name: title })).toBeVisible()
}

function execution(page: Page) {
  return page.locator('section').filter({ has: page.getByRole('heading', { name: 'Execution details' }) })
}

async function capture(page: Page, filename: string) {
  if (!screenshotFolder) return
  await mkdir(screenshotFolder, { recursive: true })
  await page.screenshot({ path: resolve(screenshotFolder, filename + '.png'), fullPage: true, animations: 'disabled' })
}

test('signs in, submits a job, receives live execution state and opens attempt history', async ({ page }) => {
  await signIn(page, 'admin', password)
  await expect(page.getByRole('status').filter({ hasText: 'Live' })).toBeVisible()
  await page.goto('/jobs/new')
  await expect(page.getByRole('heading', { name: 'Submit job' })).toBeVisible()
  await capture(page, 'job-submission')
  await submit(page, `Execution check ${run}`, { delayMs: 4500 })
  await expect(execution(page).getByText('Running', { exact: true })).toBeVisible()
  await capture(page, 'job-running')
  await expect(execution(page).getByText('Succeeded', { exact: true })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Execution attempts' })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'State history' })).toBeVisible()
  await expect(page.getByText('Worker claimed attempt')).toBeVisible()
  await capture(page, 'job-execution-history')
  await page.goto('/')
  await expect(page.getByRole('heading', { name: 'Recent jobs' })).toBeVisible()
  await expect(page.getByRole('link', { name: `Execution check ${run}`, exact: true })).toBeVisible()
  await capture(page, 'overview')
})

test('observes automatic retry and a terminal success', async ({ page }) => {
  await signIn(page, 'admin', password)
  await submit(page, `Automatic retry ${run}`, { delayMs: 250, failFirst: 1 })
  await expect(execution(page).getByText('Succeeded', { exact: true })).toBeVisible()
  await expect(page.getByText('Retry wait', { exact: true })).toBeVisible()
  await expect(page.getByText('Requested transient demonstration failure').first()).toBeVisible()
  await capture(page, 'automatic-retry')
})

test('cancels a running job and requeues a dead-lettered job', async ({ page }) => {
  await signIn(page, 'admin', password)
  await submit(page, `Cancelled execution ${run}`, { delayMs: 15000 })
  await expect(execution(page).getByText('Running', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: 'Cancel job' }).click()
  await expect(execution(page).locator('.status')).toHaveText('Cancelled')
  const title = `Recover dead letter ${run}`
  await submit(page, title, { failFirst: 1 }, 1)
  await expect(execution(page).getByText('Dead-lettered', { exact: true })).toBeVisible()
  await page.goto('/dead-letter')
  const job = page.getByRole('row').filter({ hasText: title })
  await expect(job).toBeVisible()
  await capture(page, 'dead-letter-queue')
  await job.getByRole('button', { name: 'Requeue' }).click()
  await expect(job).toHaveCount(0)
  await page.goto('/jobs')
  await page.getByRole('link', { name: title, exact: true }).click()
  await expect(execution(page).getByText('Succeeded', { exact: true })).toBeVisible()
})

test('creates and runs a fan-out and fan-in workflow', async ({ page }) => {
  await signIn(page, 'admin', password)
  await page.goto('/workflows/new')
  const title = `Validation pipeline ${run}`
  await page.getByLabel('Workflow name').fill(title)
  await page.getByRole('button', { name: 'Create workflow' }).click()
  await expect(page.getByRole('heading', { name: title })).toBeVisible()
  await expect(page.getByText('4 of 4 nodes reached a terminal state')).toBeVisible()
  await expect(page.getByRole('link', { name: 'Generate report Succeeded' })).toBeVisible()
  await capture(page, 'workflow-dag')
})

test('lists real workers, opens monitoring, and fits a mobile viewport', async ({ page }) => {
  await signIn(page, 'admin', password)
  await page.goto('/workers')
  await expect(page.getByText('Active', { exact: true })).toHaveCount(Number(process.env.DISPATCH_E2E_WORKERS ?? 2))
  await capture(page, 'workers')
  await page.goto('/monitoring')
  await expect(page.getByRole('heading', { name: 'Execution activity' })).toBeVisible()
  await capture(page, 'monitoring')
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/')
  await expect(page.getByRole('heading', { name: 'Overview' })).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390)
  await capture(page, 'mobile-overview')
  await page.getByRole('button', { name: 'Open navigation' }).click()
  await page.getByRole('navigation').getByRole('link', { name: 'Schedules' }).click()
  await expect(page.getByRole('heading', { name: 'Schedules' })).toBeVisible()
  await page.getByRole('button', { name: 'Toggle theme' }).click()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
})

test('creates, executes, pauses, and edits a recurring UTC schedule', async ({ page }) => {
  await signIn(page, 'admin', password)
  await page.goto('/schedules')
  await page.getByRole('button', { name: 'New schedule' }).click()
  const title = `Recurring probe ${run}`
  await page.getByLabel('Schedule name').fill(title)
  await page.getByLabel('Cron in UTC').fill('*/2 * * * * *')
  await page.getByRole('button', { name: 'Create schedule' }).click()
  const row = page.getByRole('row').filter({ hasText: title })
  await expect(row.getByText('Active', { exact: true })).toBeVisible()
  await expect.poll(async () => {
    const response = await page.request.get('/api/v1/jobs?search=' + encodeURIComponent(title))
    if (!response.ok()) return false
    const { items } = await response.json()
    return items.some((job: { state: string; scheduleId: string | null }) => job.scheduleId && job.state === 'SUCCEEDED')
  }).toBe(true)
  await row.getByRole('button', { name: 'Pause' }).click()
  await expect(row.getByRole('button', { name: 'Resume' })).toBeVisible()
  await row.getByRole('button', { name: 'Edit cron for ' + title }).click()
  await row.getByRole('textbox', { name: 'Cron for ' + title }).fill('0 */15 * * * *')
  await row.getByRole('button', { name: 'Save' }).click()
  await expect(row.getByText('0 */15 * * * *', { exact: true })).toBeVisible()
})

test('reconnects an interrupted stream, shows empty and not-found states, and signs out', async ({ page }) => {
  let streamConnections = 0
  const faults: string[] = []
  page.on('pageerror', error => faults.push(error.message))
  await page.route('**/api/v1/events', request => {
    streamConnections++
    if (streamConnections === 1) {
      return request.fulfill({ status: 200, headers: { 'Content-Type': 'text/event-stream' }, body: 'retry: 20\n\n' })
    }
    return request.continue()
  })
  await signIn(page, 'admin', password)
  await expect.poll(() => streamConnections).toBeGreaterThanOrEqual(2)
  await expect(page.getByRole('status').filter({ hasText: 'Live' })).toBeVisible()
  await page.goto('/jobs?search=' + encodeURIComponent('empty-' + randomUUID()))
  await expect(page.getByText('No jobs match this view.')).toBeVisible()
  await page.goto('/jobs/' + randomUUID())
  await expect(page.getByRole('alert')).toContainText('Job not found')
  const oldSession = (await page.context().cookies()).find(cookie => cookie.name === 'JSESSIONID')
  expect(oldSession).toBeDefined()
  await page.getByRole('button', { name: 'Sign out', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Sign in', exact: true })).toBeVisible()
  await page.context().addCookies([oldSession!])
  const denied = await page.request.get('/api/v1/auth/me')
  expect(denied.status()).toBe(401)
  expect(faults).toEqual([])
})

test('viewer sees read-only navigation and the API rejects a mutation', async ({ page }) => {
  await signIn(page, 'viewer', viewer)
  await expect(page.getByRole('link', { name: 'Submit job' })).toHaveCount(0)
  await page.goto('/jobs/new')
  await expect(page.getByRole('heading', { name: 'Jobs', exact: true })).toBeVisible()
  const csrf = await page.request.get('/api/v1/auth/csrf')
  const token = await csrf.json()
  const response = await page.request.post('/api/v1/jobs', { data: { name: 'blocked', handler: 'demo', payload: {} }, headers: { [token.header]: token.token } })
  expect(response.status()).toBe(403)
})
