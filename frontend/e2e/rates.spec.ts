import { expect, test } from '@playwright/test'
import { bothSizes } from './book'
import { signIn } from './people'

/** The rows are a recorded answer. Nothing here contacts the European Central Bank. */
test('the rates of a month show closed days and what a changed rate was', async ({ browser }) => {
  const mia = await signIn(browser, 'mia')
  await mia.getByRole('link', { name: 'Edited book' }).click()
  await mia.getByRole('link', { name: 'Exchange rates' }).click()
  await expect(mia.getByText(/is not downloading rates for this organisation/)).toBeVisible()
  await mia.goto(`${new URL(mia.url()).pathname}?to=2025-01-07`)
  await expect(mia.getByRole('row', { name: /^2025-01-07/ })).toContainText('0.829151.0393')
  await expect(mia.getByRole('row', { name: /^2025-01-01/ })).toContainText('Closed, no rate')
  await expect(mia.getByRole('row', { name: /^2025-01-03/ })).toContainText('USD was 1.0299 until')
  await bothSizes(mia, 'rates')
  await mia.getByRole('link', { name: 'Earlier' }).click()
  await expect(mia.getByRole('row', { name: /^2024-12-07/ })).toContainText('Closed, no rate')
})
