import { expect, test, type Page } from '@playwright/test'
import { createHash } from 'node:crypto'
import { readdirSync, readFileSync } from 'node:fs'
import { accessible, noSidewaysScroll, shot, signIn } from './people'

/** The example set for the book of these tests, with some text replaced and the checksums made right again. */
function set(changes: Record<string, [string, string]> = {}) {
  const folder = '../example/batches'
  const files = new Map(readdirSync(folder).map((f) => [f, readFileSync(`${folder}/${f}`, 'utf8')]))
  const all: [string, [string, string]][] = [
    ['policy.json', ['"Training mandate"', '"Investigation book"']],
    ['manifest.json', ['"Training mandate"', '"Investigation book"']],
    ...Object.entries(changes),
  ]
  for (const [file, [from, to]] of all) {
    const old = files.get(file)!
    const text = old.replaceAll(from, to)
    expect(text, file).not.toBe(old)
    files.set(file, text)
    files.set('manifest.json', files.get('manifest.json')!.replace(digest(old), digest(text)))
  }
  return [...files].map(([name, text]) => ({ name, mimeType: 'text/plain', buffer: Buffer.from(text) }))
}
const digest = (text: string) => createHash('sha256').update(text).digest('hex')

async function importSet(olga: Page, files: ReturnType<typeof set>, reason = '') {
  await olga.goto('/books')
  await olga.getByRole('link', { name: 'Investigation book' }).click()
  await olga.getByRole('link', { name: 'Import' }).click()
  await olga.getByLabel('Files, including manifest.json').setInputFiles(files)
  await olga.getByRole('button', { name: /^Check/ }).click()
  await olga.getByLabel(/row counts above match/).check()
  await olga.getByLabel(/^Reason/).fill(reason)
  await olga.getByRole('button', { name: 'Import', exact: true }).click()
  await expect(olga.getByRole('heading', { name: 'Imported' })).toBeVisible()
}

/** Calculates what is waiting and opens the current run. */
async function calculate(ana: Page, state: string) {
  await ana.goto('/books')
  await ana.getByRole('link', { name: 'Investigation book' }).click()
  await ana.getByRole('button', { name: /^Calculate/ }).click()
  const row = ana.getByRole('region', { name: 'Runs', exact: true }).getByRole('row').nth(1)
  await expect(row).toContainText(state)
  await row.getByRole('link').click()
  await expect(ana.getByRole('heading', { name: 'Value and P&L' })).toBeFocused()
}

async function bothSizes(page: Page, name: string) {
  await accessible(page)
  await noSidewaysScroll(page)
  await shot(page, `${name}-1440`)
  await page.setViewportSize({ width: 390, height: 844 })
  await noSidewaysScroll(page)
  await accessible(page)
  await shot(page, `${name}-390`)
  await page.setViewportSize({ width: 1440, height: 900 })
}

/** The D2 demonstration. */
test('a cash discrepancy is traced, a shock is tested and two revisions are compared', async ({ browser }) => {
  test.setTimeout(90_000)
  const olga = await signIn(browser, 'olga')
  const ana = await signIn(browser, 'ana')
  await importSet(olga, set({ 'control-cash.csv': ['8579.00', '8578.00'] }))
  await calculate(ana, 'Blocked')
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
  const cash = ana.getByRole('region', { name: 'Cash from the opening book to the statement' })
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
  await importSet(olga, set(), 'The custodian sent a corrected statement')
  await calculate(ana, 'Ready for review')
  await expect(ana.getByText('Limit breach.')).toBeVisible()
  await expect(ana.getByText('Provisional figures.')).toHaveCount(0)
  await bothSizes(ana, 'run-breach')

  // The drawer gives focus back.
  await ana.getByRole('link', { name: 'Holdings' }).click()
  await ana.getByRole('button', { name: 'AAPL' }).press('Enter')
  const drawer = ana.getByRole('dialog')
  await expect(drawer.getByRole('row', { name: /^Closing price in USD 243.36 2025-01-03 16:00:00-05:00/ })).toBeVisible()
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
  await importSet(olga, set({ 'policy.json': ['"0.75"', '"0.80"'] }))
  await calculate(ana, 'Within limit')
  await bothSizes(ana, 'run-clear')
  await ana.getByRole('link', { name: /^Exceptions/ }).click()
  await expect(ana.getByText('Units and cash agree with the statement')).toBeVisible()

  const rita = await signIn(browser, 'rita')
  await rita.goto(ana.url().replace('/breaks', '/risk'))
  await expect(rita.getByText('Trying shocks needs the Analyst role.')).toBeVisible()
  await expect(rita.getByRole('button', { name: 'Calculate' })).toHaveCount(0)

  await importSet(olga, set({ 'activity.csv': [',10,242,1,', ',-101,242,1,'] }))
  await calculate(ana, 'Invalid inputs')
  await expect(ana.getByText(/sells more than is held/)).toBeVisible()
  await expect(ana.getByText('£')).toHaveCount(0)
  await bothSizes(ana, 'run-unavailable')
})
