import { expect, test } from '@playwright/test'
import { bothSizes, calculate, exampleFor, importSet } from './book'
import { shot, signIn } from './people'

const BOOK = 'Method two book'

test('a book on method 2 shows a fee, what its checks rest on and when the rates were fixed', async ({ browser }) => {
  const olga = await signIn(browser, 'olga')
  const ana = await signIn(browser, 'ana')
  const rita = await signIn(browser, 'rita')
  await importSet(olga, BOOK, exampleFor(BOOK, {
    'activity.csv': ['flow-1,2025-01-03T09:00:00-05:00,1,FLOW,,,,,1000', 'custody,2025-01-03T09:00:00-05:00,1,FEE,,,,,-5.00'],
    'control-cash.csv': ['8579.00', '7574.00'],
  }))
  await calculate(ana, BOOK, 'Ready for review')
  await expect(ana.getByText(/fixed 7 hours 45 minutes before the close/)).toBeVisible()
  await expect(ana.getByText(/^Arithmetic check: the lines add up/)).toBeVisible()
  await expect(ana.getByRole('row', { name: /^Fees/ })).toContainText('−£4.84')
  await expect(ana.getByRole('region', { name: 'Checks on the data' })).toContainText('declared by the sender and not confirmed')
  await bothSizes(ana, 'method-two-run')

  await ana.getByRole('link', { name: 'Review', exact: true }).click()
  await expect(ana.getByRole('region', { name: 'What the checks rest on' })).toBeVisible()
  await ana.getByRole('button', { name: 'Submit for review' }).click()
  await expect(ana.getByText('Submitted for review.')).toBeVisible()
  await rita.goto(ana.url())
  await rita.getByLabel(/above the limit of 75%/).check()
  await rita.getByLabel('Comment').fill('Escalated')
  await rita.getByRole('button', { name: 'Approve' }).click()
  await rita.getByRole('button', { name: 'Publish the report' }).click()
  const [report] = await Promise.all([
    rita.waitForEvent('popup'), rita.getByRole('link', { name: /^Open to print/ }).click()])
  await expect(report.getByRole('row', { name: /^Fees/ })).toContainText('−4.84')
  await expect(report.getByRole('heading', { name: 'What the checks rest on' })).toBeVisible()
  await shot(report, 'method-two-report')
})
