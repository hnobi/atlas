import { expect, test } from '@playwright/test'
import { execFileSync } from 'node:child_process'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { bothSizes, calculate, exampleFor, importSet } from './book'
import { signIn } from './people'

const BOOK = 'Rules book'

/** What an administrator does at a terminal while people work in the browser. */
function registerPolicy(content: Buffer) {
  const { java, jar, db, password } = JSON.parse(process.env.ATLAS_CLI!)
  const folder = mkdtempSync(join(tmpdir(), 'atlas-policy-'))
  try {
    writeFileSync(join(folder, 'policy.json'), content)
    execFileSync(java, ['-jar', jar, 'register-policy', 'Example organisation', BOOK, join(folder, 'policy.json')], {
      env: { ...process.env, ATLAS_DB_URL: db, ATLAS_DB_USER: 'atlas_server', ATLAS_DB_PASSWORD: password },
    })
  } finally {
    rmSync(folder, { recursive: true })
  }
}

test('a run under a replaced policy is held until its files are imported with the new one', async ({ browser }) => {
  const olga = await signIn(browser, 'olga')
  const ana = await signIn(browser, 'ana')
  await importSet(olga, BOOK, exampleFor(BOOK))
  await calculate(ana, BOOK, 'Limit breach')
  const run = ana.url()

  const stricter = exampleFor(BOOK, {
    'policy.json': [['"version": "1"', '"version": "2"'], ['"0.75"', '"0.70"']],
  })
  registerPolicy(stricter.find((f) => f.name === 'policy.json')!.buffer)
  await ana.reload()
  await expect(ana.getByText('Policy or calendar replaced.')).toBeVisible()
  await bothSizes(ana, 'run-rules-replaced')
  await ana.getByRole('link', { name: 'Review', exact: true }).click()
  await expect(ana.getByText(/not the registered one that applies/).first()).toBeVisible()
  await expect(ana.getByRole('button', { name: /^Submit/ })).toBeDisabled()
  await bothSizes(ana, 'review-rules-replaced')
  await ana.goto(run.replace(/\/runs\/.*/, '/runs'))
  const row = ana.getByRole('region', { name: 'Runs', exact: true }).getByRole('row').nth(1)
  await expect(row).toContainText('Rules replaced')
  await expect(row.getByRole('button')).toHaveCount(0)
  await bothSizes(ana, 'queue-rules-replaced')

  await importSet(olga, BOOK, stricter, 'Stricter policy')
  await calculate(ana, BOOK, 'Limit breach', 2)
  await expect(ana.getByText('Policy or calendar replaced.')).toHaveCount(0)
  await expect(ana.getByText(/against a limit of 70%/)).toBeVisible()

  // One recorded after the cutoff does not apply, but whoever reviews the run is told.
  const later = exampleFor(BOOK, {
    'policy.json': [['"version": "1"', '"version": "3"'], ['2025-01-01T09:00:00Z', '2025-01-04T08:30:00Z']],
  })
  registerPolicy(later.find((f) => f.name === 'policy.json')!.buffer)
  await ana.getByRole('link', { name: 'Review', exact: true }).click()
  await expect(ana.getByText('A later policy exists.')).toBeVisible()
  await expect(ana.getByRole('button', { name: /^Submit/ })).toBeEnabled()
  await bothSizes(ana, 'review-later-policy')

  // Once published, the report stays as it is, but its reader learns that the policy was replaced.
  await ana.getByRole('button', { name: /^Submit/ }).click()
  await expect(ana.getByText('Submitted for review.')).toBeVisible()
  const rita = await signIn(browser, 'rita')
  await rita.goto(ana.url())
  await rita.getByLabel(/is 75.73% of the book/).check()
  await rita.getByLabel('Comment').fill('Escalated')
  await rita.getByRole('button', { name: 'Approve' }).click()
  await rita.getByRole('button', { name: 'Publish the report' }).click()
  await expect(rita.getByRole('heading', { name: 'Published report' })).toBeVisible()
  const mo = await signIn(browser, 'mo')
  await mo.goto(run.replace(/\/runs\/.*/, '/published'))
  await expect(mo.getByText('Current')).toBeVisible()
  const replaced = exampleFor(BOOK, {
    'policy.json': [['"version": "1"', '"version": "4"'], ['2025-01-01T09:00:00Z', '2025-01-02T09:00:00Z']],
  })
  registerPolicy(replaced.find((f) => f.name === 'policy.json')!.buffer)
  await mo.reload()
  await expect(mo.getByText('Out of date')).toBeVisible()
  await expect(mo.getByText('Current')).toHaveCount(0)
  await expect(mo.getByRole('link', { name: /^Open to print/ })).toBeVisible()
  await bothSizes(mo, 'published-out-of-date')
})
