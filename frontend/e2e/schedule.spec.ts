import { expect, test } from '@playwright/test'
import { rmSync } from 'node:fs'
import { join } from 'node:path'
import { bothSizes } from './book'
import { signIn } from './people'

/** What the schedule notices reaches people who never opened a terminal. */
test('late sessions and a refused set are shown, and an incident disappears once it is dealt with', async ({ browser }) => {
  test.setTimeout(90_000)
  const sam = await signIn(browser, 'sam')
  const row = sam.getByRole('row', { name: /Scheduled book/ })
  await expect(row).toContainText('2 sessions missing')
  await expect(row).toContainText('2 alerts')
  await sam.getByRole('link', { name: 'Scheduled book' }).click()
  const incidents = sam.getByRole('region', { name: 'Open incidents' })
  await expect(incidents.getByText('The files for the session closing 2025-01-08 are late.')).toBeVisible()
  await expect(incidents.getByText('The calendar ends on 2025-01-10.')).toBeVisible()
  await expect(incidents.getByRole('listitem')).toHaveCount(4)
  await bothSizes(sam, 'incidents')

  // The page finds out by itself: the server checks every 30 seconds and the page asks every 60.
  rmSync(join(process.env.ATLAS_INBOX!, 'broken'), { recursive: true })
  await expect(incidents.getByRole('listitem')).toHaveCount(3, { timeout: 75_000 })
  await expect(incidents.getByText(/was refused/)).toHaveCount(0)
})
