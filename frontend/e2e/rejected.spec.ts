import { expect, test } from '@playwright/test'
import { bothSizes, calculate, exampleFor, importSet } from './book'
import { signIn } from './people'

const BOOK = 'Rejected book'

test('a rejected session holds the next one until it is approved', async ({ browser }) => {
  const olga = await signIn(browser, 'olga')
  const ana = await signIn(browser, 'ana')
  const rita = await signIn(browser, 'rita')
  await importSet(olga, BOOK, exampleFor(BOOK))
  await calculate(ana, BOOK, 'Limit breach')
  const friday = `${ana.url()}/review`
  await importSet(olga, BOOK, exampleFor(BOOK, {}, '../example/batches-next-day'))
  await calculate(ana, BOOK, 'Limit breach') // The queue starts with the breach, which is Friday's.
  await ana.goto(friday.replace(/\/runs\/.*/, '/runs'))
  const row = ana.getByRole('region', { name: 'Runs', exact: true }).getByRole('row', { name: /2025-01-06/ })
  await expect(row).toContainText('Ready for review')
  await row.getByRole('link').click()
  await expect(ana.getByRole('heading', { name: 'Value and P&L' })).toBeFocused()
  const monday = `${ana.url()}/review`

  // Not reviewed yet: a notice, and nothing is held.
  await ana.goto(monday)
  await expect(ana.getByText('The session before this one has not been approved.')).toBeVisible()
  await bothSizes(ana, 'review-opening-unreviewed')
  await ana.getByRole('button', { name: /^Submit/ }).click()
  await expect(ana.getByText('Submitted for review.')).toBeVisible()

  await ana.goto(friday)
  await ana.getByRole('button', { name: /^Submit/ }).click()
  await expect(ana.getByText('Submitted for review.')).toBeVisible()
  await rita.goto(friday)
  await rita.getByLabel('Comment').fill('The closing price is wrong')
  await rita.getByRole('button', { name: 'Reject' }).click()
  await expect(rita.getByText('Rejected.')).toBeVisible()

  await rita.goto(monday)
  await expect(rita.getByText('Opens from a rejected session.')).toBeVisible()
  await rita.getByLabel('Comment').fill('Fine')
  await expect(rita.getByRole('button', { name: 'Approve' })).toBeDisabled()
  await bothSizes(rita, 'review-opening-rejected')
  await ana.goto(monday.replace(/\/runs\/.*/, '/runs'))
  await expect(row).toContainText('Rejected')
  await bothSizes(ana, 'queue-opening-rejected')

  await ana.goto(friday)
  await ana.getByLabel('Comment').fill('Checked with the source')
  await ana.getByRole('button', { name: /^Submit/ }).click()
  await expect(ana.getByText('Submitted for review.')).toBeVisible()
  await rita.goto(friday)
  await rita.getByLabel(/is 75.73% of the book/).check()
  await rita.getByLabel('Comment').fill('Agreed')
  await rita.getByRole('button', { name: 'Approve' }).click()
  await expect(rita.getByText('Approved. It can be published now.')).toBeVisible()
  await rita.goto(monday)
  await rita.getByLabel('Comment').fill('Fine')
  await rita.getByRole('button', { name: 'Approve' }).click()
  await expect(rita.getByText('Approved. It can be published now.')).toBeVisible()
})
