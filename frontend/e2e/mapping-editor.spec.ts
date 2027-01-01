import { expect, test, type Page } from '@playwright/test'
import { readFileSync } from 'node:fs'
import { bothSizes } from './book'
import { signIn } from './people'

const LAYOUT = '../example/layouts/semicolon'

async function mappings(page: Page) {
  await page.getByRole('link', { name: 'Edited book' }).click()
  await page.getByRole('link', { name: 'Mappings' }).click()
}

/** The whole mapping of an invented export, made without seeing its format, agreed to by a second person and used. */
test('one person writes a mapping on the page and another activates it', async ({ browser }) => {
  test.setTimeout(120_000)
  const mia = await signIn(browser, 'mia')
  await mappings(mia)
  await expect(mia.getByText('There is no mapping yet.')).toBeVisible()
  await mia.getByRole('link', { name: 'Write a mapping' }).click()
  await mia.getByLabel('Source').selectOption('Fabricated order system')
  await mia.getByLabel('Input').selectOption('Activity')
  await mia.getByLabel('Name of the mapping').fill('movements')
  await mia.getByLabel('Sample export').setInputFiles(`${LAYOUT}/activity.csv`)
  await expect(mia.getByText('Only one column was found.')).toBeVisible()
  await mia.getByLabel('Between columns').selectOption('Semicolon')
  await mia.getByLabel('Line with the column names').fill('2')
  await mia.getByLabel('Decimal sign').selectOption('Comma')
  await mia.getByLabel('Between thousands').selectOption('Point')
  await expect(mia.getByRole('row', { name: /^Kind No Deposit/ })).toBeVisible()

  const how = (field: string, choice: string) => mia.getByRole('combobox', { name: `${field}: how`, exact: true }).selectOption(choice)
  const column = async (field: string, name: string) => {
    await how(field, 'From the export')
    await mia.getByRole('combobox', { name: `${field}: column`, exact: true }).selectOption(name)
  }
  const value = async (field: string, choice: string) => {
    await how(field, 'Always the same')
    await mia.getByRole('combobox', { name: `${field}: value`, exact: true }).selectOption(choice)
  }
  const tick = (group: string, name: string) => mia.getByRole('group', { name: group, exact: true }).getByLabel(name, { exact: true }).check()
  const add = async (label: string, name: string) => {
    await mia.getByLabel(`${label}: another value`).fill(name)
    await mia.getByRole('button', { name: `${label}: add ${name}` }).click()
  }

  await mia.getByLabel('Some rows are totals and not entries').check()
  await mia.getByLabel('Column that shows a total').selectOption('Voucher')
  await tick('A total has', 'Total')
  await mia.getByRole('button', { name: 'Add a kind of row' }).click()
  await column('Event id', 'Voucher')
  await column('Occurred at', 'Day')
  await mia.getByLabel('Occurred at: and column').selectOption('Clock')
  await mia.getByLabel('Occurred at: written as').fill('dd.MM.yyyy HH:mm:ss')
  await mia.getByLabel('Occurred at: time zone').fill('America/New_York')
  await how('Sequence', 'The order of the rows')

  await mia.getByLabel('Kind 1: column that tells it').selectOption('Kind')
  await tick('Kind 1 has', 'Deposit')
  await add('Kind 1 has', 'Withdrawal')
  await value('Kind 1, type', 'Flow')
  await column('Kind 1, amount', 'Value')
  await mia.getByLabel('Kind 1, amount: sign').selectOption('Another column says it')
  await mia.getByLabel('Kind 1, amount: column with the sign').selectOption('Kind')
  await tick('Kind 1, amount is positive for', 'Deposit')
  await expect(mia.getByText(/No rule of the mapping covers this kind of row/)).toBeVisible()
  await expect(mia.getByRole('button', { name: 'Save version 1' })).toBeDisabled()
  await bothSizes(mia, 'mapping-editor')
  await add('Kind 1, amount is negative for', 'Withdrawal')

  await mia.getByRole('button', { name: 'Add a kind of row' }).click()
  await tick('Kind 2 has', 'Purchase')
  await add('Kind 2 has', 'Sale')
  await value('Kind 2, type', 'Trade')
  await how('Kind 2, instrument id', 'Taken as it is')
  await mia.getByRole('combobox', { name: 'Kind 2, instrument id: column', exact: true }).selectOption('Security')
  await column('Kind 2, units', 'Pieces')
  await mia.getByLabel('Kind 2, units: sign').selectOption('Another column says it')
  await mia.getByLabel('Kind 2, units: column with the sign').selectOption('Kind')
  await tick('Kind 2, units is positive for', 'Purchase')
  await add('Kind 2, units is negative for', 'Sale')
  await column('Kind 2, price', 'Quote')
  await column('Kind 2, fee', 'Charge')
  await expect(mia.getByText('Columns that nobody uses: Remark.')).toBeVisible()
  await expect(mia.getByText('2 rows sent, 2 made, 1 passed over.')).toBeVisible()

  mia.once('dialog', (d) => void d.dismiss())
  await mia.getByRole('link', { name: 'Session files' }).click()
  await expect(mia.getByRole('button', { name: 'Save version 1' })).toBeEnabled()
  await mia.getByRole('button', { name: 'Save version 1' }).click()
  await expect(mia.getByRole('heading', { name: 'movements, version 1' })).toBeFocused()
  await expect(mia.getByText('You wrote this version, so somebody else has to activate it.')).toBeVisible()
  const made = JSON.parse((await mia.locator('pre').textContent())!)
  const example = JSON.parse(readFileSync(`${LAYOUT}/activity.mapping.json`, 'utf8'))
  expect({ ...made, mapping_id: '', detect: [] }).toEqual({ ...example, mapping_id: '', detect: [] })

  const noor = await signIn(browser, 'noor')
  await mappings(noor)
  await noor.getByRole('link', { name: 'movements, version 1' }).click()
  await expect(noor.getByRole('row', { name: 'Occurred at Column Day and Clock, written as dd.MM.yyyy HH:mm:ss, local time of America/New_York' })).toBeVisible()
  await noor.getByLabel('Evidence').fill('Invented sample')
  await noor.getByLabel('Sample export').setInputFiles({ name: 'bad.csv', mimeType: 'text/csv',
    buffer: Buffer.from(readFileSync(`${LAYOUT}/activity.csv`, 'utf8').replace('Purchase', 'Spin-off')) })
  await expect(noor.getByText('The mapping cannot be activated with this sample.')).toBeVisible()
  await expect(noor.getByRole('button', { name: 'Activate version 1' })).toBeDisabled()
  await noor.getByLabel('Sample export').setInputFiles(`${LAYOUT}/activity.csv`)
  await expect(noor.getByRole('button', { name: 'Activate version 1' })).toBeEnabled()
  await bothSizes(noor, 'mapping-activate')
  await noor.getByRole('button', { name: 'Activate version 1' }).click()
  await expect(noor.getByText('In use', { exact: true })).toBeVisible()
  await expect(noor.getByText(/Tested with activity.csv, SHA-256/)).toBeVisible()

  await mia.getByRole('link', { name: 'Session files' }).click()
  await mia.getByLabel('Closing session').fill('2025-01-03')
  await mia.getByLabel('CSV files').setInputFiles(`${LAYOUT}/activity.csv`)
  await expect(mia.getByText('read with movements/1')).toBeVisible()
  await mia.getByRole('link', { name: 'Mappings' }).click()
  await bothSizes(mia, 'mappings')

  // The next version says what it changes.
  await noor.getByRole('link', { name: 'Change it in a new version' }).click()
  await noor.getByLabel('Sample export').setInputFiles(`${LAYOUT}/activity.csv`)
  await noor.getByLabel('Kind 2, fee: sign').selectOption('Always negative')
  await noor.getByRole('button', { name: 'Save version 2' }).click()
  await expect(noor.getByRole('row', { name: /: fee Column Charge, always negative Column Charge$/ })).toBeVisible()
})
