import { expect, type Page } from '@playwright/test'
import { createHash } from 'node:crypto'
import { readdirSync, readFileSync } from 'node:fs'
import { accessible, noSidewaysScroll, shot } from './people'

type Change = [from: string, to: string]
type Changes = Record<string, Change | Change[]>

/** A higher limit, recorded after the cutoff of the example, and a cutoff at which it applies. */
export const HIGHER_LIMIT: Changes = {
  'policy.json': [['"version": "1"', '"version": "2"'], ['"0.75"', '"0.80"'], ['2025-01-01T09:00:00Z', '2025-01-04T08:30:00Z']],
  'manifest.json': ['2025-01-04T08:00:00Z', '2025-01-04T09:00:00Z'],
}

/** The example set for one book, with some text replaced and the checksums made right again. */
export function exampleFor(book: string, changes: Changes = {}) {
  const folder = '../example/batches'
  const files = new Map(readdirSync(folder).map((f) => [f, readFileSync(`${folder}/${f}`, 'utf8')]))
  const all: [string, Change][] = [
    ['policy.json', ['"Training mandate"', `"${book}"`]],
    ['manifest.json', ['"Training mandate"', `"${book}"`]],
    ...Object.entries(changes).flatMap(([file, c]) =>
      (Array.isArray(c[0]) ? (c as Change[]) : [c as Change]).map((one): [string, Change] => [file, one])),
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
export const digest = (text: string | Buffer) => createHash('sha256').update(text).digest('hex')

export async function importSet(olga: Page, book: string, files: ReturnType<typeof exampleFor>, reason = '') {
  await olga.goto('/books')
  await olga.getByRole('link', { name: book }).click()
  await olga.getByRole('link', { name: 'Import' }).click()
  await olga.getByLabel('Files, including manifest.json').setInputFiles(files)
  await olga.getByRole('button', { name: /^Check/ }).click()
  await olga.getByLabel(/row counts above match/).check()
  await olga.getByLabel(/^Reason/).fill(reason)
  await olga.getByRole('button', { name: 'Import', exact: true }).click()
  await expect(olga.getByRole('heading', { name: 'Imported' })).toBeVisible()
}

/** Calculates what is waiting and opens the current run. */
export async function calculate(ana: Page, book: string, state: string, revision = 1) {
  await ana.goto('/books')
  await ana.getByRole('link', { name: book }).click()
  await ana.getByRole('button', { name: /^Calculate/ }).click()
  const row = ana.getByRole('region', { name: 'Runs', exact: true }).getByRole('row').nth(1)
  await expect(row).toContainText(`revision ${revision}`)
  await expect(row).toContainText(state)
  await row.getByRole('link').click()
  await expect(ana.getByRole('heading', { name: 'Value and P&L' })).toBeFocused()
}

export async function bothSizes(page: Page, name: string) {
  await accessible(page)
  await noSidewaysScroll(page)
  await shot(page, `${name}-1440`)
  await page.setViewportSize({ width: 390, height: 844 })
  await noSidewaysScroll(page)
  await accessible(page)
  await shot(page, `${name}-390`)
  await page.setViewportSize({ width: 1440, height: 900 })
}
