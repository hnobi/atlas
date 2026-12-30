import { expect, test } from '@playwright/test'
import { readdirSync } from 'node:fs'
import { accessible, noSidewaysScroll, shot, signIn } from './people'

const set = (name: string) => readdirSync(`../example/${name}`).map((f) => `../example/${name}/${f}`)

/** The D1 demonstration. */
test('an import is completed, calculated, and its blocked book comes first', async ({ browser }) => {
  const olga = await signIn(browser, 'olga')
  await olga.getByRole('link', { name: 'Training mandate' }).click()
  await olga.getByRole('link', { name: 'Import' }).click()
  await expect(olga.getByRole('heading', { name: 'Import', level: 1 })).toBeFocused()

  // A set with errors is explained cell by cell and cannot be imported.
  const files = olga.getByLabel('Files, including manifest.json')
  await files.setInputFiles(set('batches-rejected'))
  await olga.getByRole('button', { name: /^Check/ }).click()
  await expect(olga.getByRole('heading', { name: '2 problems found' })).toBeFocused()
  await expect(olga.getByRole('table').getByText('Error:').first()).toBeVisible()
  await expect(olga.getByRole('button', { name: 'Import', exact: true })).toBeDisabled()
  const download = olga.waitForEvent('download')
  await olga.getByRole('button', { name: /Download problem list/ }).click()
  expect((await download).suggestedFilename()).toBe('atlas-problems.csv')
  await accessible(olga)
  await expect(olga.getByRole('columnheader', { name: 'Rejected' })).toBeInViewport({ ratio: 1 })
  await shot(olga, 'import-rejected-1440')
  await olga.setViewportSize({ width: 390, height: 844 })
  await noSidewaysScroll(olga)
  await accessible(olga)
  await shot(olga, 'import-rejected-390')
  await olga.setViewportSize({ width: 1440, height: 900 })

  // The next choice starts again: nothing about the old files remains.
  await files.setInputFiles(set('batches-valuation-break'))
  await expect(olga.getByText('2 problems found')).toHaveCount(0)
  await olga.getByRole('button', { name: /^Check/ }).click()
  await expect(olga.getByRole('heading', { name: 'No problems found' })).toBeVisible()
  const commit = olga.getByRole('button', { name: 'Import', exact: true })
  await expect(commit).toBeDisabled()
  await olga.getByLabel(/row counts above match/).check()
  await commit.click()
  await expect(olga.getByRole('heading', { name: 'Imported' })).toBeFocused()
  await expect(olga.getByText('It is waiting for an analyst to calculate it.')).toBeVisible()
  await accessible(olga)

  // The analyst sees it, and starts the calculation from the keyboard.
  const ana = await signIn(browser, 'ana')
  await expect(ana.getByRole('row').nth(1)).toContainText('Training mandate')
  await expect(ana.getByRole('row').nth(1)).toContainText('1 import to calculate')
  await ana.getByRole('link', { name: 'Training mandate' }).press('Enter')
  await ana.getByRole('button', { name: /^Calculate/ }).press('Enter')
  await expect(ana.getByText('Calculation requested for the session closing 2025-01-03.')).toBeVisible()
  const runs = ana.getByRole('region', { name: 'Runs', exact: true })
  await expect(runs.getByRole('row').nth(1)).toContainText('Blocked')
  await expect(runs.getByRole('row').nth(1)).toContainText('Provisional')
  await expect(ana.getByText('No imports are waiting')).toBeVisible()
  await accessible(ana)
  await shot(ana, 'queue-blocked-1440')

  await ana.getByRole('link', { name: 'Atlas' }).click()
  await expect(ana.getByRole('row').nth(1)).toContainText('Training mandate')
  await expect(ana.getByRole('row').nth(1)).toContainText('1 run to resolve')
  await expect(ana.getByRole('row').nth(2)).toContainText('A quiet book')
  await accessible(ana)
  await shot(ana, 'books-1440')
  await ana.setViewportSize({ width: 390, height: 844 })
  await noSidewaysScroll(ana)
  await expect(ana.getByText('1 run to resolve')).toBeInViewport({ ratio: 1 })
  await shot(ana, 'books-390')
})

test('a correction replaces the blocked run, and the same files again change nothing', async ({ browser }) => {
  const olga = await signIn(browser, 'olga')
  const ana = await signIn(browser, 'ana')
  await ana.getByRole('link', { name: 'Training mandate' }).click()

  async function importSet(name: string) {
    await olga.getByRole('link', { name: 'Atlas' }).click()
    await olga.getByRole('link', { name: 'Training mandate' }).click()
    await olga.getByRole('link', { name: 'Import' }).click()
    await olga.getByLabel('Files, including manifest.json').setInputFiles(set(name))
    await olga.getByRole('button', { name: /^Check/ }).click()
    await olga.getByLabel(/row counts above match/).check()
    await olga.getByRole('button', { name: 'Import', exact: true }).click()
    await expect(olga.getByRole('heading', { name: 'Imported' })).toBeVisible()
  }
  await importSet('batches')
  await ana.reload()
  await ana.getByRole('button', { name: /^Calculate/ }).click()
  const runs = ana.getByRole('region', { name: 'Runs', exact: true })
  await expect(runs.getByRole('row').nth(1)).toContainText('Ready for review')
  await expect(runs.getByRole('row').nth(1)).toContainText('Limit breach')
  await expect(runs.getByRole('row')).toHaveCount(2)

  await ana.getByLabel('Include superseded').click()
  await expect(ana).toHaveURL(/superseded=1/)
  await expect(runs.getByRole('row')).toHaveCount(3)
  await expect(runs.getByText('Superseded', { exact: true })).toHaveCount(1)
  await shot(ana, 'queue-superseded-1440')
  await ana.goBack()
  await expect(runs.getByRole('row')).toHaveCount(2)

  await importSet('batches-valuation-break')
  await expect(olga.getByText(/have since been corrected. Nothing changed/)).toBeVisible()
})

test('an ended session hides everything, and a reviewer gets no actions', async ({ browser }) => {
  const rita = await signIn(browser, 'rita')
  await rita.getByRole('link', { name: 'Training mandate' }).click()
  await expect(rita.getByRole('region', { name: 'Runs', exact: true })).toBeVisible()
  await expect(rita.getByRole('button', { name: /alculate/ })).toHaveCount(0)
  await expect(rita.getByRole('link', { name: 'Import' })).toHaveCount(0)
  await rita.goto(rita.url().replace('/runs', '/imports'))
  await expect(rita.getByText('Importing needs the Operations role')).toBeVisible()
  await rita.goBack()
  await expect(rita.getByRole('region', { name: 'Runs', exact: true })).toBeVisible()

  await rita.context().clearCookies()
  await rita.getByLabel('Limit breaches only').click()
  await expect(rita.getByRole('link', { name: 'Sign in to Atlas' })).toBeVisible()
  await expect(rita.getByText('Training mandate')).toHaveCount(0)
  await accessible(rita)
})

test('signing out ends the session on the server', async ({ browser }) => {
  const ana = await signIn(browser, 'ana')
  await ana.getByRole('button', { name: 'Sign out' }).click()
  await expect(ana.getByRole('link', { name: 'Sign in to Atlas' })).toBeVisible()
  expect((await ana.request.get('/v1/books')).status()).toBe(401)
  const app = await ana.request.get('/books')
  expect(app.status()).toBe(200)
  expect(app.headers()['content-security-policy']).toContain("default-src 'self'")
})
