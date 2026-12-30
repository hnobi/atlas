import AxeBuilder from '@axe-core/playwright'
import { expect, type Browser, type Page } from '@playwright/test'

export const shot = (page: Page, name: string) => page.screenshot({ path: `test-results/${name}.png`, fullPage: true })

/** A separate browser profile per person. Fails the test if the page reports any error. */
export async function signIn(browser: Browser, who: string): Promise<Page> {
  const context = await browser.newContext({ baseURL: process.env.ATLAS_URL })
  const page = await context.newPage()
  page.on('pageerror', (e) => expect.soft(e.message, `${who}: page error`).toBe(''))
  page.on('console', (m) => {
    // The browser itself logs every 4xx answer. Those are asserted where they matter.
    if (m.type() === 'error' && !m.text().startsWith('Failed to load resource')) expect.soft(m.text()).toBe('')
  })
  await page.goto('/')
  await page.getByRole('link', { name: 'Sign in to Atlas' }).click()
  await page.locator('input[name=username]').fill(who)
  await page.locator('input[name=username]').press('Enter')
  await expect(page.getByText(`Signed in as ${who}`)).toBeVisible()
  return page
}

export async function accessible(page: Page) {
  const found = await new AxeBuilder({ page }).analyze()
  expect(found.violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target).join(' ')}`)).toEqual([])
}

export async function noSidewaysScroll(page: Page) {
  expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
}
