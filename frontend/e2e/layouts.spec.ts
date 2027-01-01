import { expect, test } from '@playwright/test'
import { readFileSync } from 'node:fs'
import { bothSizes, calculate } from './book'
import { signIn } from './people'

const EXPORTS = '../example/layouts/semicolon'
const NAMES = ['opening-positions', 'opening-cash', 'control-positions', 'control-cash']

/** An invented export is loaded as it was downloaded, corrected once, and found again behind a figure. */
test('exports in another layout load as they are, and a figure leads back to their rows', async ({ browser }) => {
  const olga = await signIn(browser, 'olga')
  await olga.getByRole('link', { name: 'Mapped book' }).click()
  await olga.getByRole('link', { name: 'Session files' }).click()
  await olga.getByLabel('Closing session').fill('2025-01-03')
  await expect(olga.getByText('11 files are missing.')).toBeVisible()
  const activity = readFileSync(`${EXPORTS}/activity.csv`, 'utf8')
  const broken = activity.replace('Total;', 'x-1;03.01.2025;11:00:00;Spin-off;US0378331005;1;1;1;;Invented\nTotal;')
  const add = async (files: Parameters<ReturnType<typeof olga.getByLabel>['setInputFiles']>[0]) => {
    await olga.getByLabel('CSV files').setInputFiles(files)
    await expect(olga.getByText('Uploading…')).toHaveCount(0)
  }
  await add([...NAMES.map((n) => `${EXPORTS}/${n}.csv`), ...['instruments', 'prices-opening', 'prices-closing', 'fx-opening', 'fx-closing', 'actions'].map((n) => `../example/batches/${n}.csv`)])
  await add({ name: 'Movements.csv', mimeType: 'text/csv', buffer: Buffer.from(broken) })
  await expect(olga.getByText('1 of 3 rows could not be read.')).toBeVisible()
  await expect(olga.getByText(/nobody has decided what it means/)).toBeVisible()
  await expect(olga.getByText('Columns that nobody uses: Remark.')).toBeVisible()
  await bothSizes(olga, 'layout-rejected')
  await olga.getByRole('button', { name: 'Take out Activity, 2025-01-03' }).click()
  await expect(olga.getByText(/1 file is missing/)).toBeVisible()
  await add({ name: 'Movements.csv', mimeType: 'text/csv', buffer: Buffer.from(activity) })

  const names = await olga.getByRole('form').evaluateAll((forms) => forms.map((f) => f.getAttribute('aria-label')!))
  expect(names).toHaveLength(11)
  for (const name of names) {
    const form = olga.getByRole('form', { name, exact: true })
    const source = form.getByLabel('Source', { exact: true })
    if (!(await source.inputValue())) await source.fill('Invented market data')
    await form.getByLabel('The source states that it is').check()
    await form.getByRole('button', { name: 'Save details' }).click()
    await expect(form).toBeHidden()
  }
  await olga.getByRole('button', { name: 'Check this session' }).click()
  await expect(olga.getByRole('heading', { name: 'No problems found' })).toBeFocused()
  await olga.getByRole('button', { name: 'Import', exact: true }).click()
  await expect(olga.getByRole('heading', { name: 'Imported' })).toBeFocused()

  const ana = await signIn(browser, 'ana')
  await calculate(ana, 'Mapped book', 'Ready for review')
  await ana.getByRole('button', { name: 'Fees' }).click()
  await ana.getByRole('link', { name: /^activity-2025-01-03.csv row 2/ }).first().click()
  await expect(ana.getByRole('heading', { name: 'activity-2025-01-03.csv row 2' })).toBeFocused()
  await expect(ana.getByRole('heading', { name: 'As it was sent: Movements.csv, line 4' })).toBeVisible()
  await expect(ana.getByRole('row', { name: 'Charge 1' })).toBeVisible()
  await expect(ana.getByRole('row', { name: 'occurred_at 2025-01-03T10:15:00-05:00' })).toBeVisible()
  await bothSizes(ana, 'source-row')
})
