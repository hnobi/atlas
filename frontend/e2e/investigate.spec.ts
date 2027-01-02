import { expect, test } from '@playwright/test'
import { bothSizes, calculate, exampleFor, HIGHER_LIMIT, importSet } from './book'
import { accessible, shot, signIn } from './people'

const BOOK = 'Investigation book'
const set = (changes?: Parameters<typeof exampleFor>[1]) => exampleFor(BOOK, changes)

/** The D2 demonstration. */
test('a cash discrepancy is traced, a shock is tested and two revisions are compared', async ({ browser }) => {
  test.setTimeout(90_000)
  const olga = await signIn(browser, 'olga')
  const ana = await signIn(browser, 'ana')
  await importSet(olga, BOOK, set({ 'control-cash.csv': ['8579.00', '8578.00'] }))
  await calculate(ana, BOOK, 'Blocked')
  await expect(ana.getByText('Provisional figures.')).toBeVisible()
  await expect(ana.getByText('Limit breach.')).toBeVisible()
  await bothSizes(ana, 'run-provisional')
  await ana.setViewportSize({ width: 390, height: 844 })
  await ana.getByRole('region', { name: 'Drivers of the P&L' }).scrollIntoViewIfNeeded()
  await expect(ana.getByRole('columnheader', { name: /^In GBP/ })).toBeInViewport({ ratio: 1 })
  await ana.setViewportSize({ width: 1440, height: 900 })
  const first = ana.url()

  // Every driver on the page is the one the API gave.
  const drivers = await (await ana.request.get(first.replace('/books', '/v1/books') + '/drivers')).json()
  const table = ana.getByRole('region', { name: 'Drivers of the P&L' })
  for (const name of ['market', 'execution', 'income', 'fees', 'currency']) {
    const shown = await table.getByRole('row', { name: new RegExp(`^${name}`, 'i') }).getByRole('cell').last().innerText()
    expect(shown.replace('−', '-').replace(/[£+,]/g, ''), name).toBe(drivers[name])
  }
  await table.getByRole('button', { name: 'Execution' }).press('Enter')
  await expect(ana.getByRole('row', { name: /fill-1.*10 × \(243.36 − 242\).*activity.csv row 2/ })).toBeVisible()
  await bothSizes(ana, 'run-driver')

  // Trace the dollar, by keyboard.
  await ana.getByRole('link', { name: /^Exceptions/ }).press('Enter')
  await ana.getByRole('button', { name: 'Cash differs from the statement' }).press('Enter')
  await expect(ana.getByRole('heading', { name: 'Cash differs from the statement' })).toBeFocused()
  const cash = ana.getByRole('region', { name: 'Cash in USD from the opening book to the statement' })
  await expect(cash.getByRole('row', { name: /^Trade fill-1.*−\$2,421.*\$8,579.00.*activity.csv row 2/ })).toBeVisible()
  await expect(cash.getByRole('row', { name: /^Reported.*\$8,578.00.*control-cash.csv row 1/ })).toBeVisible()
  await expect(cash.getByRole('row', { name: /^Expected less reported.*\+\$1.00/ })).toBeVisible()
  await cash.scrollIntoViewIfNeeded()
  await expect(cash.getByRole('cell', { name: /^control-cash.csv/ })).toBeInViewport({ ratio: 1 })
  await ana.getByLabel('Assign to').selectOption('olga')
  await ana.getByRole('button', { name: 'Assign', exact: true }).click()
  await expect(ana.getByText('Assigned it to olga')).toBeVisible()
  await ana.getByLabel('Comment', { exact: true }).last().fill('One dollar short.\n<b>Ask the custodian</b>')
  await ana.getByRole('button', { name: 'Add comment' }).click()
  await expect(ana.getByText('<b>Ask the custodian</b>')).toBeVisible()
  await expect(ana.getByRole('row', { name: /^Cash differs.*olga/ })).toBeVisible()
  await bothSizes(ana, 'breaks')

  // The source is corrected, never the figures.
  await importSet(olga, BOOK, set(), 'The custodian sent a corrected statement')
  await calculate(ana, BOOK, 'Ready for review', 2)
  await expect(ana.getByText('Limit breach.')).toBeVisible()
  await expect(ana.getByText('Provisional figures.')).toHaveCount(0)
  await bothSizes(ana, 'run-breach')

  // The drawer gives focus back.
  await ana.getByRole('link', { name: 'Holdings' }).click()
  await ana.getByRole('button', { name: 'AAPL' }).press('Enter')
  const drawer = ana.getByRole('dialog')
  await expect(drawer.getByRole('row', { name: /^Closing price \$243.36 2025-01-03 16:00:00-05:00/ })).toBeVisible()
  await expect(drawer.getByRole('row', { name: /^GBP per EUR, 2025-01-03 0.82993 2025-01-03 14:15:00\+01:00/ })).toBeVisible()
  await accessible(ana)
  await shot(ana, 'holding-1440')
  await ana.keyboard.press('Escape')
  await expect(drawer).toHaveCount(0)
  await expect(ana.getByRole('button', { name: 'AAPL' })).toBeFocused()
  await ana.getByRole('button', { name: /^Units/ }).press('Enter')
  await expect(ana.getByRole('columnheader', { name: /^Units/ })).toHaveAttribute('aria-sort', 'descending')
  await expect(ana.getByRole('button', { name: /^Units/ })).toBeFocused()
  await bothSizes(ana, 'holdings')

  // Test a shock.
  await ana.getByRole('link', { name: 'Risk', exact: true }).click()
  await ana.getByLabel(/^Equity prices, change/).fill('-100')
  await ana.getByLabel(/^Value of USD in GBP, change/).fill('0')
  await ana.getByLabel(/^Value of USD in GBP, change/).press('Enter')
  const result = ana.getByRole('region', { name: 'Hypothetical result, in GBP' })
  await expect(result.getByRole('row', { name: 'Stressed value £6,913.26' })).toBeVisible()
  await expect(ana.getByRole('row', { name: 'Stressed value £22,962.24' })).toBeVisible()
  await ana.reload()
  await expect(result.getByRole('row', { name: 'Stressed value £6,913.26' })).toBeVisible()
  await ana.getByRole('button', { name: 'Reset to the mandate' }).click()
  await expect(ana.getByText(/have changed since/)).toBeVisible()
  await bothSizes(ana, 'risk')
  await ana.getByLabel(/^Value of USD in GBP, change/).fill('-100')
  await ana.getByRole('button', { name: 'Calculate' }).click()
  await expect(ana.getByRole('alert')).toContainText('nonpositive FX rate')

  // The first run is as it was, and points here.
  const second = ana.url().replace(/\/risk.*/, '')
  await ana.goto(first)
  await expect(ana.getByText('Provisional figures.')).toBeVisible()
  await ana.getByRole('link', { name: 'Open the replacement' }).click()
  await expect(ana).toHaveURL(second)

  await ana.getByRole('link', { name: 'Compare revisions' }).click()
  await expect(
    ana.getByRole('row', { name: /Control cash 2025-01-03, USD amount 8578.00 8579.00 control-cash.csv row 1/ }),
  ).toBeVisible()
  await expect(ana.getByRole('row', { name: 'Status Blocked Ready for review –' })).toBeVisible()
  await expect(ana.getByText('The custodian sent a corrected statement')).toBeVisible()
  await bothSizes(ana, 'compare')
})

test('a clear run and a run without figures look different, and a reviewer cannot act', async ({ browser }) => {
  test.setTimeout(60_000)
  const olga = await signIn(browser, 'olga')
  const ana = await signIn(browser, 'ana')
  await importSet(olga, BOOK, set(HIGHER_LIMIT))
  await calculate(ana, BOOK, 'Within limit', 3)
  await bothSizes(ana, 'run-clear')
  await ana.getByRole('link', { name: /^Exceptions/ }).click()
  await expect(ana.getByText('Units and cash agree with the statement')).toBeVisible()

  const rita = await signIn(browser, 'rita')
  await rita.goto(ana.url().replace('/breaks', '/risk'))
  await expect(rita.getByText('Trying shocks needs the Analyst role.')).toBeVisible()
  await expect(rita.getByRole('button', { name: 'Calculate' })).toHaveCount(0)

  await importSet(olga, BOOK, set({ ...HIGHER_LIMIT, 'activity.csv': [',10,242,1,', ',-101,242,1,'] }))
  await calculate(ana, BOOK, 'Invalid inputs', 4)
  await expect(ana.getByText(/sells more than is held/)).toBeVisible()
  await expect(ana.getByText('£')).toHaveCount(0)
  await bothSizes(ana, 'run-unavailable')
})
