import { expect, test, type Page } from '@playwright/test'
import { readFileSync } from 'node:fs'
import { bothSizes } from './book'
import { signIn } from './people'

const ISIN = 'US0378331005'
const custody = (name: string) => ({ name: 'custody.csv', mimeType: 'text/csv',
  buffer: Buffer.from(readFileSync('../example/layouts/semicolon/control-positions.csv', 'utf8').replace(ISIN, name)) })

async function at(page: Page, link: string) {
  await page.getByRole('navigation').getByRole('link', { name: link }).click()
}

async function confirm(page: Page, version: number) {
  await at(page, 'Instruments')
  await page.getByRole('link', { name: ISIN }).click()
  await page.getByLabel('Evidence').fill('Invented notice')
  if (version === 2) await bothSizes(page, 'instrument-confirm')
  await page.getByRole('button', { name: `Confirm version ${version}` }).click()
  await expect(page.getByText(`Version ${version}: proposed`)).toContainText('by noor')
}

/** A share that Atlas knows changes its ticker. The names and dates are invented. */
test('a new ticker waits for two people, and the stored file is then read again', async ({ browser }) => {
  test.setTimeout(120_000)
  const mia = await signIn(browser, 'mia')
  const noor = await signIn(browser, 'noor')
  for (const page of [mia, noor]) await page.getByRole('link', { name: 'Named book' }).click()

  await at(mia, 'Instruments')
  await mia.getByRole('link', { name: 'Propose an instrument' }).click()
  await mia.getByLabel('ID in Atlas').fill(ISIN)
  await mia.getByLabel('Name', { exact: true }).fill('Example share')
  await mia.getByRole('combobox', { name: 'Kind', exact: true }).selectOption('Share')
  await mia.getByLabel('Issuer').fill('Example plc')
  await mia.getByLabel('Listing 1: market code, such as XNAS').fill('xnas')
  await mia.getByLabel('Identifier 1: value').fill(ISIN)
  await mia.getByLabel('Identifier 1: first day').fill('2000-01-01')
  await mia.getByRole('button', { name: 'Add an identifier' }).click()
  await mia.getByLabel('Identifier 2: kind').selectOption('Ticker')
  await mia.getByLabel('Identifier 2: value').fill('OLDX')
  await mia.getByLabel('Identifier 2: exchange').selectOption('XNAS')
  await mia.getByLabel('Identifier 2: first day').fill('2000-01-01')
  await bothSizes(mia, 'instrument-form')
  await mia.getByRole('button', { name: 'Propose it' }).click()
  await expect(mia.getByRole('heading', { name: ISIN })).toBeFocused()
  await expect(mia.getByText('You proposed this, so somebody else has to confirm it.')).toBeVisible()
  await confirm(noor, 1)

  await at(mia, 'Mappings')
  await mia.getByRole('link', { name: 'semicolon-control-positions, version 1' }).click()
  await mia.getByRole('link', { name: 'Change it in a new version' }).click()
  await mia.getByLabel('Sample export').setInputFiles(custody('OLDX'))
  await mia.getByRole('combobox', { name: 'Instrument id: how' }).selectOption('Looked up by its name in the export')
  await mia.getByLabel('Instrument id: kind of name').selectOption('Ticker')
  await mia.getByRole('combobox', { name: 'Instrument id: column' }).selectOption('Paper')
  await mia.getByLabel('Instrument id: market code, such as XNAS').fill('XNAS')
  await expect(mia.getByText('1 row sent, 1 made', { exact: false })).toBeVisible()
  await bothSizes(mia, 'mapping-lookup')
  await mia.getByRole('button', { name: 'Save version 2' }).click()
  await expect(mia.getByRole('heading', { name: 'semicolon-control-positions, version 2' })).toBeFocused()
  await at(noor, 'Mappings')
  await noor.getByRole('link', { name: 'semicolon-control-positions, version 2' }).click()
  await expect(noor.getByRole('row', { name: /^Instrument id The instrument with the ticker in column Paper at XNAS Column Paper$/ })).toBeVisible()
  await noor.getByLabel('Evidence').fill('Invented sample')
  await noor.getByLabel('Sample export').setInputFiles(custody('OLDX'))
  await noor.getByRole('button', { name: 'Activate version 2' }).click()
  await expect(noor.getByText('In use', { exact: true })).toBeVisible()

  await at(mia, 'Session files')
  await mia.getByLabel('Closing session').fill('2025-01-03')
  await mia.getByLabel('CSV files').setInputFiles(custody('NEWX'))
  await expect(mia.getByText('No confirmed instrument had this name on 2025-01-03', { exact: false }).first()).toBeVisible()
  await bothSizes(mia, 'instrument-unknown-file')
  await mia.getByRole('link', { name: 'say which instrument it is' }).click()
  await expect(mia.getByRole('row', { name: /^Ticker NEWX at XNAS 2025-01-03 custody.csv/ })).toBeVisible()
  await bothSizes(mia, 'instruments')
  await mia.getByRole('link', { name: 'Say which instrument it is' }).click()
  await mia.getByLabel('Instrument that Atlas knows').fill(ISIN)
  await bothSizes(mia, 'instrument-known')
  await mia.getByRole('link', { name: 'Add it to Example share' }).click()
  await mia.getByLabel('Identifier 2: last day, if it ended').fill('2025-01-02')
  await mia.getByLabel('Identifier 3: first day').fill('2025-01-03')
  await mia.getByRole('button', { name: 'Propose it' }).click()
  await expect(mia.getByText('You proposed this, so somebody else has to confirm it.')).toBeVisible()
  await confirm(noor, 2)

  await at(mia, 'Instruments')
  await mia.reload()
  await mia.getByRole('link', { name: 'Known now. Read the file again' }).click()
  await mia.getByRole('button', { name: 'Read again: Control positions, 2025-01-03' }).click()
  await expect(mia.getByText(`Instruments found: ${ISIN}/2.`)).toBeVisible()
  await expect(mia.getByText('read with semicolon-control-positions/2')).toBeVisible()
})
