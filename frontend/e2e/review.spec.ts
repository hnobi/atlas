import { expect, test } from '@playwright/test'
import { readFileSync } from 'node:fs'
import { bothSizes, calculate, digest, exampleFor, importSet } from './book'
import { accessible, noSidewaysScroll, shot, signIn } from './people'

const BOOK = 'Approval book'
const COMMENT = 'Concentration excess escalated to the portfolio manager.'

/** The D3 demonstration. */
test('two people approve a breach, a stale review is refused and one report is published', async ({ browser }) => {
  test.setTimeout(120_000)
  const olga = await signIn(browser, 'olga')
  const ana = await signIn(browser, 'ana')
  const rita = await signIn(browser, 'rita')
  await importSet(olga, BOOK, exampleFor(BOOK))
  await calculate(ana, BOOK, 'Ready for review')
  await ana.getByRole('link', { name: 'Review', exact: true }).click()
  await expect(ana.getByRole('heading', { name: 'Review', exact: true })).toBeFocused()
  await bothSizes(ana, 'review-draft')
  await ana.getByRole('button', { name: 'Submit for review' }).click()
  await expect(ana.getByText('Submitted for review.')).toBeVisible()
  await expect(ana.getByRole('button', { name: 'Approve' })).toBeDisabled()
  await expect(ana.getByText('This needs the Reviewer role').first()).toBeVisible()

  // Rita finds it in the queue and starts to decide.
  await rita.goto('/books')
  await rita.getByRole('link', { name: BOOK }).click()
  await rita.getByLabel('Status').selectOption('Waiting for a reviewer')
  await rita.getByRole('region', { name: 'List of runs' }).getByRole('link').click()
  await rita.getByRole('link', { name: 'Review', exact: true }).click()
  const acknowledge = rita.getByLabel(/above the limit of 75%/)
  await expect(rita.getByRole('button', { name: 'Approve' })).toBeDisabled()
  await expect(rita.getByText('Acknowledge every breach first')).toBeVisible()
  await acknowledge.check()
  await rita.getByLabel('Comment').fill(COMMENT)
  await expect(rita.getByRole('button', { name: 'Approve' })).toBeEnabled()
  await bothSizes(rita, 'review-deciding')

  // A correction arrives first, so what she is about to approve is no longer what she looked at.
  const corrected = exampleFor(BOOK, { 'prices-closing.csv': ['243.36', '243.40'] })
  await importSet(olga, BOOK, corrected, 'Late price')
  await calculate(ana, BOOK, 'Ready for review', 2)
  await rita.getByRole('button', { name: 'Approve' }).click()
  await expect(rita.getByRole('alert')).toContainText('Your decision was not recorded.')
  await expect(rita.getByText('A later revision has replaced this run')).toBeVisible()
  await expect(rita.getByRole('button', { name: 'Approve' })).toBeDisabled()
  await expect(rita.getByLabel('Comment')).toHaveValue(COMMENT)
  await expect(rita.getByText('Superseded.')).toBeVisible()
  await bothSizes(rita, 'review-stale')

  // The replacement goes all the way, with the keyboard.
  await ana.getByRole('link', { name: 'Review', exact: true }).click()
  await ana.getByRole('button', { name: 'Submit for review' }).press('Enter')
  await expect(ana.getByText('Submitted for review.')).toBeVisible()
  await rita.getByRole('link', { name: 'Open the replacement' }).click()
  await expect(rita.getByText('2, calculated by ana')).toBeVisible()
  await rita.getByRole('link', { name: 'Review', exact: true }).press('Enter')
  await expect(acknowledge).not.toBeChecked()
  await acknowledge.press('Space')
  await rita.getByLabel('Comment').fill(COMMENT)
  await rita.getByRole('button', { name: 'Approve' }).press('Enter')
  await expect(rita.getByText('Approved. It can be published now.')).toBeVisible()
  await expect(rita.getByRole('heading', { name: 'Published report' })).toHaveCount(0)
  await rita.getByRole('button', { name: 'Publish the report' }).press('Enter')
  await expect(rita.getByRole('heading', { name: 'Published report' })).toBeVisible()
  await expect(rita.getByText('Limit breach.')).toBeVisible()
  await bothSizes(rita, 'review-published')

  // The portfolio manager sees the report and nothing else of the book.
  const mo = await signIn(browser, 'mo')
  await mo.goto(rita.url())
  await expect(mo.getByRole('heading', { name: 'Published reports' })).toBeVisible()
  await expect(mo.getByRole('link', { name: 'Review queue' })).toHaveCount(0)
  await expect(mo.getByText('Current')).toBeVisible()
  await bothSizes(mo, 'published')
  const [file] = await Promise.all([
    mo.waitForEvent('download'),
    mo.getByRole('link', { name: /^Download JSON/ }).click(),
  ])
  const bytes = readFileSync(await file.path())
  await expect(rita.getByText(digest(bytes))).toBeVisible()
  expect(JSON.parse(bytes.toString()).unresolved_breaches).toHaveLength(1)
  const [report] = await Promise.all([
    mo.waitForEvent('popup'),
    mo.getByRole('link', { name: /^Open to print/ }).click(),
  ])
  await expect(report.getByText('Unresolved limit breach.')).toBeVisible()
  await expect(report.getByText(COMMENT)).toBeVisible()
  await shot(report, 'report-1440')
  await report.setViewportSize({ width: 390, height: 844 })
  await noSidewaysScroll(report)
  // One tall window: a full-page capture of a page this narrow repeats its first screen.
  await report.setViewportSize({ width: 390, height: 3200 })
  await report.screenshot({ path: 'test-results/report-390.png' })
  await report.pdf({ path: 'test-results/report.pdf', format: 'A4', margin: { top: '15mm', bottom: '15mm', left: '15mm', right: '15mm' } })
  const page = await mo.context().request.get(report.url())
  await expect(rita.getByText(digest(await page.body()))).toBeVisible()

  // A later correction leaves the report as it is and says so.
  await importSet(olga, BOOK, exampleFor(BOOK, { 'prices-closing.csv': ['243.36', '243.50'] }), 'Final price')
  await calculate(ana, BOOK, 'Ready for review', 3)
  await mo.reload()
  await expect(mo.getByText('The correction is not published yet')).toBeVisible()
  expect(digest(await (await mo.context().request.get(report.url())).body())).toBe(digest(await page.body()))
  await ana.getByRole('link', { name: 'Compare', exact: true }).click()
  await expect(ana.getByRole('heading', { name: 'As originally published' })).toBeVisible()
  await accessible(ana)
})
