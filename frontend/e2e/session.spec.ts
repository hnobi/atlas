import { expect, test } from '@playwright/test'
import { readFileSync } from 'node:fs'
import { bothSizes, calculate } from './book'
import { signIn } from './people'

const FOLDER = '../example/batches'
interface Batch { role: string; session: string; file: string; producing_system: string; export_id: string; exported_at: string; row_count: number }

/** The example is loaded without its manifest. The journey types what the manifest says about each file. */
test('the files of a session become an import without a manifest', async ({ browser }) => {
  const batches = (JSON.parse(readFileSync(`${FOLDER}/manifest.json`, 'utf8')) as { batches: Batch[] }).batches
  const olga = await signIn(browser, 'olga')
  await olga.getByRole('link', { name: 'Collected book' }).click()
  await olga.getByRole('link', { name: 'Session files' }).click()
  await expect(olga.getByRole('heading', { name: 'Session files', level: 1 })).toBeFocused()
  await olga.getByLabel('Closing session').fill('2025-01-03')
  await expect(olga.getByText('11 files are missing.')).toBeVisible()

  // One drop per source, and a file that belongs to another day.
  await olga.getByLabel('Exported at, in UTC, if they share it').fill(batches[0]!.exported_at.slice(0, 19))
  for (const source of new Set(batches.map((b) => b.producing_system))) {
    await olga.getByLabel('Source of these files').fill(source)
    await olga.getByLabel('CSV files').setInputFiles(
      batches.filter((b) => b.producing_system === source).map((b) => `${FOLDER}/${b.file}`))
    await expect(olga.getByText('Uploading…')).toHaveCount(0)
  }
  await expect(olga.getByText('11 files need details.')).toBeVisible()
  await olga.getByLabel('CSV files').setInputFiles('../example/batches-next-day/control-cash.csv')
  await expect(olga.getByText('control-cash.csv was not added.')).toBeVisible()
  await expect(olga.getByText(/first row is dated 2025-01-06/)).toBeVisible()
  await bothSizes(olga, 'session-files')
  await olga.getByRole('button', { name: 'Leave it out' }).click()

  for (const b of batches) {
    const name = `${b.role.replaceAll('_', ' ').toLowerCase().replace(/^./, (c) => c.toUpperCase())}, ${b.session}`
    const form = olga.getByRole('form', { name: new RegExp(`^${name}$`, 'i') })
    await expect(form.getByLabel('Source', { exact: true })).toHaveValue(b.producing_system)
    await expect(form.getByLabel('Rows, as the source states them')).toHaveValue('')
    if (b.role === 'CONTROL_CASH') {
      // This source says nothing about its file, so Olga answers for it.
      await form.getByLabel('Exported at, in UTC').fill('')
      await form.getByLabel(/I have checked it/).check()
    } else {
      await form.getByLabel('Export ID').fill(b.export_id)
      await form.getByLabel('Rows, as the source states them').fill(String(b.row_count))
      await form.getByLabel('The source states that it is').check()
    }
    await form.getByRole('button', { name: 'Save details' }).click()
    await expect(form).toBeHidden() // Folds away once enough is stated.
  }
  await olga.getByRole('button', { name: 'Check this session' }).click()
  await expect(olga.getByRole('heading', { name: 'No problems found' })).toBeFocused()
  await bothSizes(olga, 'session-checked')
  await olga.getByRole('button', { name: 'Import', exact: true }).click()
  await expect(olga.getByRole('heading', { name: 'Imported' })).toBeFocused()

  const ana = await signIn(browser, 'ana')
  await calculate(ana, 'Collected book', 'Ready for review')
  const unstated = ana.getByText('Not stated by the source').locator('..')
  await expect(unstated.getByRole('listitem')).toHaveCount(3)
  await expect(unstated).toContainText('olga confirmed it instead: Control cash 2025-01-03.')
  await bothSizes(ana, 'run-unstated')
})
