import { QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeAll, expect, test, vi } from 'vitest'
import { App } from './App'
import type { Batch } from './api/client'
import { BatchRows } from './pages/ImportPage'
import { createQueryClient } from './session'

beforeAll(() => {
  // The test page has no dialogs of its own. The browser tests cover the real ones.
  HTMLDialogElement.prototype.showModal = function () {
    this.open = true
  }
  HTMLDialogElement.prototype.close = function () {
    this.open = false
    this.dispatchEvent(new Event('close'))
  }
})

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const status = { attention: 0, waitingImports: 0, missingSessions: 0, alerts: 0 }
const book = (id: string, roles = ['ANALYST']) => ({
  id, name: `Book ${id}`, organisation: 'Org', currency: 'GBP', revision: 3, roles, status,
})
const timing = {
  declaredCutoff: '2025-01-04T08:00:00Z', ingestedAt: '2025-01-04T08:03:20.123456Z', ingestionDelay: 'PT3M20.123456S',
  ingestionDelayText: '3 minutes 20 seconds after the cutoff', calculatedAt: '2025-01-04T09:00:01Z',
}
const run = (submittedBy: string) => ({
  id: submittedBy, openingDate: '2025-01-02', closingDate: '2025-01-03', knowledgeCutoff: '2025-01-04T08:00:00Z',
  revision: 1, job: 'SUCCEEDED', data: 'BLOCKED', risk: 'PROVISIONAL', openingSuperseded: false, openingRejected: false, rulesReplaced: false, sessionRemoved: false, rateReplaced: false,
  recordedAt: '2025-01-04T09:00:00Z', method: 1, submittedBy, timing,
})
const waitingImport = {
  manifestId: 'm1', openingDate: '2025-01-02', closingDate: '2025-01-03', knowledgeCutoff: '2025-01-04T08:00:00Z',
  importedBy: 'olga', receivedAt: '2025-01-04T09:00:00Z', runSuperseded: false, repeated: false, sessionRemoved: false,
}

type Answer = unknown | ((request: Request) => Promise<Response>)
const json = (body: unknown, code = 200) =>
  new Response(JSON.stringify(body), { status: code, headers: { 'Content-Type': 'application/json' } })

/** Answers by "METHOD path". The object can be changed while a test runs. */
function serve(answers: Record<string, Answer>) {
  const all: Record<string, Answer> = { 'GET /v1/me': { subject: 'ana' }, ...answers }
  const requests: Request[] = []
  vi.stubGlobal('fetch', async (request: Request) => {
    requests.push(request.clone())
    const answer = all[`${request.method} ${new URL(request.url).pathname}`]
    if (answer === undefined) throw new Error(`Unexpected ${request.method} ${request.url}`)
    return typeof answer === 'function' ? answer(request) : json(answer)
  })
  return { all, requests }
}

function open(path: string) {
  render(
    <QueryClientProvider client={createQueryClient()}>
      <MemoryRouter initialEntries={[path]}>
        <App />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

test('an answer for the previous book that arrives late is not shown', async () => {
  let answerA = (_: Response) => {}
  serve({
    'GET /v1/books': { items: [book('a'), book('b')] },
    'GET /v1/books/a/waiting': { missingSessions: [], incidents: [], rateIncidents: [], instrumentIncidents: [], imports: [] },
    'GET /v1/books/b/waiting': { missingSessions: [], incidents: [], rateIncidents: [], instrumentIncidents: [], imports: [] },
    'GET /v1/books/a/runs': () => new Promise<Response>((resolve) => (answerA = resolve)),
    'GET /v1/books/b/runs': { items: [run('person of b')] },
  })
  open('/books/a/runs')
  await screen.findByText('Loading runs…')
  await userEvent.selectOptions(screen.getByLabelText('Book'), 'b')
  await screen.findByText('person of b')
  answerA(json({ items: [run('person of a')] }))
  await new Promise((r) => setTimeout(r, 50))
  expect(screen.queryByText('person of a')).toBeNull()
  expect(screen.getByText('person of b')).toBeTruthy()
})

test('the previous book is not shown while the next one loads', async () => {
  serve({
    'GET /v1/books': { items: [book('a'), book('b')] },
    'GET /v1/books/a/waiting': { missingSessions: [], incidents: [], rateIncidents: [], instrumentIncidents: [], imports: [] },
    'GET /v1/books/b/waiting': { missingSessions: [], incidents: [], rateIncidents: [], instrumentIncidents: [], imports: [] },
    'GET /v1/books/a/runs': { items: [run('person of a')] },
    'GET /v1/books/b/runs': () => new Promise<Response>(() => {}),
  })
  open('/books/a/runs')
  await screen.findByText('person of a')
  await userEvent.selectOptions(screen.getByLabelText('Book'), 'b')
  await screen.findByText('Loading runs…')
  expect(screen.queryByText('person of a')).toBeNull()
})

test('changing a filter never leaves the old rows under the new filter', async () => {
  const server = serve({
    'GET /v1/books': { items: [book('a')] },
    'GET /v1/books/a/waiting': { missingSessions: [], incidents: [], rateIncidents: [], instrumentIncidents: [], imports: [] },
    'GET /v1/books/a/runs': { items: [run('someone')] },
  })
  open('/books/a/runs')
  await screen.findByText('someone')
  server.all['GET /v1/books/a/runs'] = () => new Promise<Response>(() => {})
  await userEvent.selectOptions(screen.getByLabelText('Status'), 'ready')
  await screen.findByText('Loading runs…')
  expect(screen.queryByText('someone')).toBeNull()
})

test('when the session ends, everything private disappears', async () => {
  const server = serve({
    'GET /v1/books': { items: [book('a')] },
    'GET /v1/books/a/waiting': { missingSessions: [], incidents: [], rateIncidents: [], instrumentIncidents: [], imports: [] },
    'GET /v1/books/a/runs': { items: [run('someone')] },
  })
  open('/books/a/runs')
  await screen.findByText('someone')
  const ended = async () => json({ code: 'SIGN_IN_REQUIRED', message: 'Sign in', traceId: 't' }, 401)
  for (const path of Object.keys(server.all)) server.all[path] = ended
  await userEvent.selectOptions(screen.getByLabelText('Status'), 'blocked')
  await screen.findByRole('link', { name: 'Sign in to Atlas' })
  expect(document.body.textContent).not.toMatch(/someone|Book a|ana/)
})

test('after silence, trying again repeats the same request with the same key', async () => {
  const server = serve({
    'GET /v1/books': { items: [book('a')] },
    'GET /v1/books/a/waiting': { missingSessions: [], imports: [waitingImport], incidents: [], rateIncidents: [], instrumentIncidents: [] },
    'GET /v1/books/a/runs': { items: [] },
    'POST /v1/books/a/runs': () => Promise.reject(new TypeError('network')),
  })
  open('/books/a/runs')
  await userEvent.click(await screen.findByRole('button', { name: /^Calculate/ }))
  await screen.findByText(/It may still have started/)
  server.all['POST /v1/books/a/runs'] = async () => json({ id: 'r', statusUrl: '/' }, 202)
  await userEvent.click(screen.getByRole('button', { name: 'Try again' }))
  await screen.findByText(/Calculation requested for the session closing 2025-01-03/)
  const sent = server.requests.filter((r) => r.method === 'POST')
  expect(sent).toHaveLength(2)
  expect(sent[1]!.headers.get('Idempotency-Key')).toBe(sent[0]!.headers.get('Idempotency-Key'))
  expect(await sent[1]!.text()).toBe(await sent[0]!.text())
})

test('a stale book is explained and nothing is retried by itself', async () => {
  const server = serve({
    'GET /v1/books': { items: [book('a')] },
    'GET /v1/books/a/waiting': { missingSessions: ['2025-01-07'], incidents: [], rateIncidents: [], instrumentIncidents: [], imports: [waitingImport] },
    'GET /v1/books/a/runs': { items: [] },
    'POST /v1/books/a/runs': async () => json({ code: 'BOOK_REVISION_STALE', message: 'x', traceId: 't' }, 409),
  })
  open('/books/a/runs')
  expect((await screen.findByText(/session closing 2025-01-07/)).textContent).toContain('Missing')
  await userEvent.click(await screen.findByRole('button', { name: /^Calculate/ }))
  await screen.findByText(/Someone else changed this book first/)
  expect(server.requests.filter((r) => r.method === 'POST')).toHaveLength(1)
})

test('only the right role is offered an action', async () => {
  serve({
    'GET /v1/books': { items: [book('a', ['REVIEWER'])] },
    'GET /v1/books/a/waiting': { missingSessions: [], imports: [waitingImport], incidents: [], rateIncidents: [], instrumentIncidents: [] },
    'GET /v1/books/a/runs': { items: [run('someone')] },
  })
  open('/books/a/runs')
  await screen.findByText('Needs an analyst')
  expect(screen.queryByRole('button', { name: /alculate/ })).toBeNull()
  expect(screen.queryByRole('link', { name: 'Import' })).toBeNull()
})

test('an unknown book says so without saying whether it exists', async () => {
  serve({ 'GET /v1/books': { items: [book('a')] } })
  open('/books/zzz/runs')
  await screen.findByText('There is no such book, or you do not have access to it.')
})

test('a failure to load is not shown as an empty list, and can be retried', async () => {
  const server = serve({
    'GET /v1/books': async () => json({ code: 'BAD', message: 'Refused here', traceId: 'trace-1' }, 400),
  })
  open('/books')
  const alert = await screen.findByRole('alert')
  expect(alert.textContent).toContain('trace-1')
  server.all['GET /v1/books'] = { items: [] }
  await userEvent.click(within(alert).getByRole('button', { name: 'Try again' }))
  await waitFor(() => expect(screen.getByText('ana', { selector: 'code' })).toBeTruthy())
})

test('a rejected cell is marked in words, and an unreadable file has no rows', () => {
  const batch: Batch = {
    role: 'CONTROL_CASH', session: '2025-01-03', file: 'cash.csv', producingSystem: 'x', mappingVersion: 'x',
    basis: ['SETTLED'], statedComplete: true, rowsDeclared: 2, rowsRead: 2, rowsAccepted: 1, rowsRejected: 1, columns: ['currency', 'basis'],
    rows: [{ row: 1, line: 2, values: ['USD', 'SETTLED'], errorColumns: ['basis'] }],
  }
  render(<BatchRows batch={batch} />)
  expect(screen.getByText('Error:').closest('td')?.textContent).toBe('Error: SETTLED')
  expect(screen.getByRole('cell', { name: 'USD' })).toBeTruthy()
  expect(screen.getByText('1 more row is not shown.')).toBeTruthy()
  cleanup()
  render(<BatchRows batch={{ ...batch, rowsRead: undefined }} />)
  expect(document.body.textContent).toBe('')
})

const detail = (id: string, changes = {}) => ({
  ...run('ana'), id, data: 'READY_FOR_REVIEW', risk: 'CLEAR', review: 'DRAFT', currency: 'GBP', openingValue: '100.00',
  netFlow: '0.00', closingValue: '90.00', pnl: '-10.00', externalValuation: 'UNVERIFIED', exceptions: [], largeFlows: [], independence: [], unstated: [], replacedRates: [], ...changes,
})
const line = { label: 'fill-9', calculation: '1 × (2 − 3)', usd: '-1.00', local: '-1.00', currency: 'USD', gbp: '-0.80', sources: [{ file: 'activity.csv', row: 4, line: 5 }] }
const bridge = {
  timeZone: 'America/New_York', openingClose: '2025-01-02T21:00:00Z', closingClose: '2025-01-03T21:00:00Z',
  openingUsd: '125', openingGbp: '100.00', netFlowUsd: '0', netFlowGbp: '0.00',
  drivers: [
    { name: 'MARKET', usd: '-12.50', gbp: '-10.01' },
    { name: 'CURRENCY', gbp: '0.02' },
  ],
  roundingGbp: '-0.01', residualGbp: '0.00', pnlGbp: '-10.00', closingUsd: '112.5', closingGbp: '90.00',
  openingBook: 'UNVERIFIED', externalValuation: 'UNVERIFIED',
}
const risk = {
  maxWeight: '0.75', breaches: [], equityShock: '-0.20', usdInGbpShock: '-0.05', baselineGbp: '90.00',
  equityEffectGbp: '-10.00', currencyEffectGbp: '-4.00', stressedGbp: '76.00', changeGbp: '-14.00',
}
const scenario = (id: string, equityShock: string, stressedGbp: string) => ({
  ...risk, id, runId: 'r1', equityShock, stressedGbp, provisional: false, modelVersion: '1', createdBy: 'ana',
  createdAt: '2025-01-05T09:00:00Z',
})
const cashBreak = { id: 'x1', kind: 'CASH', expected: '10.00', reported: '9.00', difference: '1.00' }
const at = (path: string) => `GET /v1/books/a/runs/${path}`
/** The amounts of the first balance stand beside the list, as older clients read them. */
const cashOf = (...balances: object[]) => ({ ...balances[0], balances })
const books = { 'GET /v1/books': { items: [book('a')] } }

test('a driver shows its signed amounts and opens the rows behind it', async () => {
  serve({ ...books, [at('r1')]: detail('r1'), [at('r1/bridge')]: bridge, [at('r1/bridge/lines')]: { items: [line] } })
  open('/books/a/runs/r1')
  const table = within(await screen.findByRole('region', { name: 'Drivers of the P&L' }))
  expect(within(table.getByRole('row', { name: /^Market/ })).getByText('−£10.01')).toBeTruthy()
  expect(within(table.getByRole('row', { name: /^Currency/ })).getByText('None')).toBeTruthy()
  table.getByRole('button', { name: 'Market' }).focus()
  await userEvent.keyboard('{Enter}')
  expect(await screen.findByRole('row', { name: /fill-9.*activity.csv row 4/ })).toBeTruthy()
  expect(screen.getAllByText('America/New_York')).toHaveLength(1)
})

/** Answers with one item a page, and refuses the last page once. */
function paged<T>(items: T[]) {
  let refused = false
  return async (request: Request) => {
    const n = Number(new URL(request.url).searchParams.get('cursor') ?? 0)
    if (n === items.length - 1 && !refused) {
      refused = true
      return json({ code: 'X', message: 'Not now', traceId: 't' }, 400)
    }
    return json({ items: [items[n]], nextCursor: n + 1 < items.length ? String(n + 1) : undefined })
  }
}

test('fees, taxes and interest have lines of their own, and a large flow is pointed out', async () => {
  const drivers = [
    { name: 'INTEREST', usd: '0.75', gbp: '0.60' },
    { name: 'FEES', usd: '-6.00', gbp: '-4.84' },
    { name: 'TAXES', usd: '-1.50', gbp: '-1.21' },
  ]
  const flow = { ...line, label: 'out-1', calculation: '-4000', usd: '-4000', local: '-4000', gbp: '-3223.34' }
  serve({
    ...books, [at('r1')]: detail('r1', { method: 2, largeFlows: [{ eventId: 'out-1', amountUsd: '-4000', openingPct: '-11.63', currency: 'USD', amount: '-4000' }] }),
    [at('r1/bridge')]: { ...bridge, drivers }, [at('r1/bridge/lines')]: { items: [flow] },
  })
  open('/books/a/runs/r1')
  const table = within(await screen.findByRole('region', { name: 'Drivers of the P&L' }))
  expect(table.getByRole('row', { name: 'Interest +$0.75 +£0.60' })).toBeTruthy()
  expect(table.getByRole('row', { name: 'Fees −$6.00 −£4.84' })).toBeTruthy()
  expect(table.getByRole('row', { name: 'Taxes −$1.50 −£1.21' })).toBeTruthy()
  expect(screen.getByText('Large flow.').closest('p')?.textContent).toContain('out-1 moves −$4,000, which is −11.63% of the opening value')
  await userEvent.click(screen.getByRole('link', { name: 'See its row' }))
  expect(await screen.findByRole('row', { name: /out-1/ })).toBeTruthy()
})

test('old rates, late rates and another FX policy are pointed out, and each currency has its own effect', async () => {
  const day = { session: '2025-04-21', currency: 'USD' }
  const currencies = {
    effects: [
      { opening: { amount: '10000', currency: 'USD' }, effect: { amount: '5.07', currency: 'GBP' } },
      { opening: { amount: '1000', currency: 'EUR' }, effect: { amount: '-1.25', currency: 'GBP' } },
      { opening: { amount: '20', currency: 'CHF' }, effect: { amount: '0.00', currency: 'GBP' } },
    ],
    carriedRates: [{ ...day, fixedOn: '2025-04-17', ageDays: 4 }],
    lateRates: [{ ...day, publishedAfter: '1 day 2 hours after the fixing' }],
    cash: [], policyChanges: [{ setting: 'fixing_time', before: '14:15', after: '16:00' }],
  }
  serve({
    ...books, [at('r1')]: detail('r1', { method: 3, currencies }), [at('r1/bridge')]: bridge,
    [at('r2')]: detail('r2', { method: 2 }), [at('r2/bridge')]: bridge,
  })
  open('/books/a/runs/r1')
  const table = within(await screen.findByRole('region', { name: 'Value and effect by currency' }))
  expect(table.getByRole('row', { name: 'USD $10,000 +£5.07' })).toBeTruthy()
  expect(table.getByRole('row', { name: 'EUR €1,000 −£1.25' })).toBeTruthy()
  expect(table.getByRole('row', { name: 'CHF CHF 20 £0.00' })).toBeTruthy()
  const note = (title: string) => screen.getByText(title).closest('p')?.textContent
  expect(note('Older exchange rate.')).toContain('2025-04-21 uses the USD rate of 2025-04-17, 4 days old, because nothing was fixed on 2025-04-21.')
  expect(note('Late exchange rate.')).toContain('was published 1 day 2 hours after the fixing')
  expect(note('FX policy changed.')).toContain('Fixing time was 14:15 at the opening and is 16:00 at the close')
  cleanup()
  open('/books/a/runs/r2')
  await screen.findByRole('region', { name: 'Drivers of the P&L' })
  expect(screen.queryByText('Effect of each currency')).toBeNull()
  expect(screen.queryByText('Older exchange rate.')).toBeNull()
})

test('a price in pence is shown as quoted and as the pounds that were used', async () => {
  const source = { file: 'prices.csv', row: 2, line: 3 }
  const quote = { observedAt: '2025-01-03T16:30:00Z', availableAt: '2025-01-03T17:00:00Z', sourceId: 'px', source }
  const stated = { amount: '200', source, file: 'positions.csv', producingSystem: 'Bank' }
  const share = {
    instrumentId: 'L1', symbol: 'UKS', units: '200', priceUsd: '3.23', valueUsd: '645.29', valueGbp: '520.00', weightPct: '1.79',
    localDriversGbp: '20.00', overLimit: false, currency: 'GBP', price: '2.60', value: '520.00',
  }
  serve({
    ...books, [at('r1')]: detail('r1'), [at('r1/holdings')]: { items: [share] },
    [at('r1/bridge')]: { ...bridge, drivers: [{ name: 'MARKET', gbp: '8.06' }, { name: 'CURRENCY', gbp: '2.00' }] },
    [at('r1/bridge/lines')]: { items: [
      { label: 'L1', calculation: '200 × (2.60 − 2.50)', gbp: '20.00', local: '20.00', currency: 'GBP', sources: [source] }] },
    [at('r1/instruments/L1')]: {
      instrumentId: 'L1', symbol: 'UKS', venue: 'XLON', opening: stated, reported: stated, expected: '200', difference: '0',
      openingPrice: { ...quote, price: '250', unit: 'GBX', scaledPrice: '2.50', currency: 'GBP' },
      closingPrice: { ...quote, price: '2.60', unit: 'GBP', scaledPrice: '2.60', currency: 'GBP' },
      rates: [{ ...quote, session: '2025-01-03', currency: 'USD', perEuro: '1.0299' }], steps: [], value: '520.00', currency: 'GBP',
      valueUsd: '645.29', valueGbp: '520.00', weightPct: '1.79', localPnlUsd: '24.82', localPnlGbp: '20.00',
    },
  })
  open('/books/a/runs/r1/holdings')
  expect(await screen.findByRole('row', { name: /^UKS L1 200 .* £2\.60 £520\.00 1\.79%/ })).toBeTruthy()
  await userEvent.click(screen.getByRole('button', { name: 'UKS' }))
  const drawer = within(await screen.findByRole('dialog', { name: 'L1' }))
  expect(await drawer.findByRole('row', { name: /^Opening price 250 GBX, which is £2\.50 2025-01-03/ })).toBeTruthy()
  expect(drawer.getByRole('row', { name: /^Closing price £2\.60 2025-01-03/ })).toBeTruthy()
  expect(drawer.getByRole('row', { name: /^USD per EUR, 2025-01-03 1\.0299/ })).toBeTruthy()
  expect(drawer.getByText('Value', { selector: 'dt' }).nextElementSibling?.textContent).toBe('£520.00')
  cleanup()
  open('/books/a/runs/r1?driver=MARKET')
  expect(await screen.findByRole('row', { name: /^L1 200 × \(2\.60 − 2\.50\) \+£20\.00 \+£20\.00/ })).toBeTruthy()
  expect(screen.getByRole('row', { name: 'Market Several currencies +£8.06' })).toBeTruthy()
  expect(screen.getByRole('row', { name: 'Currency None +£2.00' })).toBeTruthy()
})

test('registered sources say how independent each check is, and what has changed since', async () => {
  const strength = (check: string, level: string, reason: string, now: object = {}) => ({ check, level, reason, ...now })
  const independence = [
    strength('UNITS', 'INDEPENDENT', 'Confirmed until 2027-06-30'),
    strength('CASH', 'INDEPENDENT', 'Confirmed until 2027-06-30', { levelNow: 'SAME_PARTY', reasonNow: 'One bank operates both' }),
    strength('EXTERNAL_VALUATION', 'MISSING', 'Nothing was supplied to compare with'),
  ]
  const serveRun = (changes: object) =>
    serve({ ...books, [at('r1')]: detail('r1', changes), [at('r1/bridge')]: bridge })
  serveRun({ independence })
  open('/books/a/runs/r1')
  let checks = await screen.findByRole('region', { name: 'Checks on the data' })
  expect(fact(checks, 'Units')).toBe('Agree. Independent. Confirmed until 2027-06-30.')
  expect(fact(checks, 'Cash')).toBe(
    'Agrees. Independent. Confirmed until 2027-06-30. This has changed since the run was calculated: '
      + 'Same party, so only a check of consistency. One bank operates both.')
  expect(fact(checks, 'External valuation')).toBe('Not checked, nothing to compare with')
  cleanup()
  serveRun({
    method: 2,
    evidence: { units: 'DECLARED', cash: 'DECLARED', externalValuation: 'MISSING' },
    independence: [strength('UNITS', 'UNKNOWN', 'Bank is not registered'), strength('CASH', 'SHARED_SOURCE', 'Both rest on Hub')],
  })
  open('/books/a/runs/r1')
  checks = await screen.findByRole('region', { name: 'Checks on the data' })
  expect(fact(checks, 'Units')).toBe('Agree. Independence is declared by the sender and not confirmed. Bank is not registered.')
  expect(fact(checks, 'Cash')).toBe('Agrees. Shares a source, so agreeing proves little. Both rest on Hub.')
})

test('a run says what each check rests on, and method 1 says nothing about it', async () => {
  const evidence = { units: 'DECLARED', cash: 'DECLARED', externalValuation: 'SHARED_SOURCE' }
  const serveRun = (changes: object) =>
    serve({ ...books, [at('r1')]: detail('r1', changes), [at('r1/bridge')]: bridge, [at('r1/reviews')]: underReview('v1') })
  serveRun({ method: 2, evidence, exceptions: [cashBreak] })
  open('/books/a/runs/r1')
  const checks = await screen.findByRole('region', { name: 'Checks on the data' })
  const declared = 'Independence is declared by the sender and not confirmed.'
  expect(fact(checks, 'Units')).toBe(`Agree. ${declared}`)
  expect(fact(checks, 'Cash')).toBe(`Differs. ${declared}`)
  expect(fact(checks, 'External valuation')).toMatch(/^Agrees\. It shares its source with the prices or rates/)
  cleanup()
  serveRun({ method: 2, evidence: { ...evidence, externalValuation: 'DECLARED' }, externalValuation: 'BREAK' })
  open('/books/a/runs/r1/review')
  const rests = await screen.findByRole('region', { name: 'What the checks rest on' })
  expect(fact(rests, 'External valuation')).toBe(`Differs. ${declared}`)
  cleanup()
  serveRun({ method: 2, evidence: { ...evidence, externalValuation: 'MISSING' } })
  open('/books/a/runs/r1')
  const missing = await screen.findByRole('region', { name: 'Checks on the data' })
  expect(fact(missing, 'External valuation')).toBe('Not checked, nothing to compare with')
  cleanup()
  serveRun({ externalValuation: 'VERIFIED' })
  open('/books/a/runs/r1')
  const before = await screen.findByRole('region', { name: 'Checks on the data' })
  expect([fact(before, 'Units'), fact(before, 'External valuation')]).toEqual([undefined, 'Agrees'])
})

test('the arithmetic check is no check of the data, and the time from fixing to close is stated', async () => {
  const rateGap = {
    opening: 'PT6H45M', openingText: '6 hours 45 minutes before the close',
    closing: 'PT7H45M', closingText: '7 hours 45 minutes before the close',
  }
  const page = async (changes: object) => {
    cleanup()
    serve({ ...books, [at('r1')]: detail('r1', changes), [at('r1/bridge')]: bridge })
    open('/books/a/runs/r1')
    return (await screen.findByRole('region', { name: 'What moved the value' })).textContent
  }
  const differs = await page({ rateGap })
  expect(differs).toContain('Arithmetic check: the lines add up to the P&L with £0.00 left over. This tests the calculation and not the data')
  expect(differs).toContain('fixed 7 hours 45 minutes before the close, and 6 hours 45 minutes before the close in the opening session.')
  expect(screen.getByRole('region', { name: 'Checks on the data' }).textContent).not.toMatch(/arithmetic|unexplained/i)
  const same = await page({ rateGap: { ...rateGap, openingText: rateGap.closingText } })
  expect(same).not.toContain('in the opening session')
  expect(await page({})).not.toContain('exchange rates were fixed')
})

test('a long driver is shown a page at a time, and a page that fails can be asked for again', async () => {
  const lines = ['fill-1', 'fill-2', 'fill-3'].map((label) => ({ ...line, label }))
  const server = serve({
    ...books, [at('r1')]: detail('r1'), [at('r1/bridge')]: bridge, [at('r1/bridge/lines')]: paged(lines),
  })
  open('/books/a/runs/r1?driver=MARKET')
  await screen.findByRole('row', { name: /fill-1/ })
  expect(screen.queryByRole('row', { name: /fill-2/ })).toBeNull()
  await userEvent.click(screen.getByRole('button', { name: 'Show more rows' }))
  await screen.findByRole('row', { name: /fill-2/ })
  await userEvent.click(screen.getByRole('button', { name: 'Show more rows' }))
  await screen.findByText(/Not now/)
  expect(screen.getByRole('row', { name: /fill-1/ })).toBeTruthy()
  await userEvent.click(screen.getByRole('button', { name: 'Try again' }))
  await screen.findByRole('row', { name: /fill-3/ })
  expect(screen.queryByRole('button', { name: 'Show more rows' })).toBeNull()
  expect(new URL(server.requests.at(-1)!.url).searchParams.get('driver')).toBe('MARKET')
})

test('cash that is not all shown says so between the entries and the total', async () => {
  const steps = [1, 2, 3].map((n) => ({
    eventId: `flow-${n}`, occurredAt: '2025-01-03T10:00:00-05:00', type: 'FLOW', calculation: '1', effect: '1', currency: 'USD',
    balance: String(n), source: { file: 'activity.csv', row: n, line: n + 1 },
  }))
  const stated = { amount: '0.00', file: 'c.csv', producingSystem: 's', source: { file: 'c.csv', row: 1, line: 2 } }
  serve({
    ...books, [at('r1')]: detail('r1', { data: 'BLOCKED', risk: 'PROVISIONAL', exceptions: [cashBreak] }),
    [at('r1/bridge')]: bridge, [at('r1/exceptions/x1')]: { exception: cashBreak, notes: [], assignees: [], version: '"0"' },
    [at('r1/cash')]: cashOf({ currency: 'USD', opening: stated, expected: '3', reported: stated, difference: '3' }), [at('r1/cash/steps')]: paged(steps),
  })
  open('/books/a/runs/r1/breaks?exception=x1')
  await screen.findByText(/More entries come here/)
  await userEvent.click(screen.getByRole('button', { name: 'Show more entries' }))
  await screen.findByRole('row', { name: /flow-2/ })
  expect(screen.getByText(/More entries come here/)).toBeTruthy()
  await userEvent.click(screen.getByRole('button', { name: 'Show more entries' }))
  await userEvent.click(await screen.findByRole('button', { name: 'Try again' }))
  await screen.findByRole('row', { name: /flow-3/ })
  expect(screen.queryByText(/More entries come here/)).toBeNull()
})

test('each currency shows its own cash, and a side that states nothing is not zero', async () => {
  const stated = (file: string, amount?: string) => ({
    file, producingSystem: 's', ...(amount && { amount, source: { file, row: 1, line: 2 } }),
  })
  const step = (eventId: string, currency: string, effect: string, balance: string) => ({
    eventId, occurredAt: '2025-01-03T10:00:00-05:00', type: 'CONVERSION', calculation: '-1000 - 2', effect, balance, currency,
    source: { file: 'activity.csv', row: 1, line: 2 },
  })
  const pounds = { id: 'x1', kind: 'CASH', currency: 'GBP', expected: '780.00' }
  serve({
    ...books, [at('r1')]: detail('r1', {
      data: 'BLOCKED', risk: 'PROVISIONAL', method: 3, exceptions: [pounds],
      largeFlows: [{ eventId: 'in-1', amountUsd: '1240.96', openingPct: '12.00', currency: 'GBP', amount: '1000' }],
      currencies: {
        effects: [], carriedRates: [], lateRates: [], policyChanges: [],
        cash: [{ currency: 'USD', opening: '5000', expected: '3998' }, { currency: 'GBP', expected: '780.00', overdraft: '250' }],
      },
    }),
    [at('r1/bridge')]: bridge, [at('r1/exceptions/x1')]: { exception: pounds, notes: [], assignees: [], version: '"0"' },
    [at('r1/cash')]: cashOf(
      { currency: 'USD', opening: stated('o.csv', '5000'), expected: '3998', reported: stated('c.csv', '3998'), difference: '0' },
      { currency: 'GBP', opening: stated('o.csv'), expected: '780.00', reported: stated('c.csv') },
    ),
    [at('r1/cash/steps')]: { items: [step('fx-1', 'USD', '-1002', '3998'), step('fx-1', 'GBP', '780.00', '780.00')] },
  })
  open('/books/a/runs/r1')
  await screen.findByText(/in-1 moves \+£1,000/)
  const cash = await screen.findByRole('region', { name: 'Cash by currency' })
  expect(within(cash).getByRole('row', { name: 'USD $5,000 $3,998 None' })).toBeTruthy()
  expect(within(cash).getByRole('row', { name: 'GBP None £780.00 £250' })).toBeTruthy()
  cleanup()

  open('/books/a/runs/r1/breaks?exception=x1')
  const inPounds = within(await screen.findByRole('region', { name: /^Cash in GBP from/ }))
  expect(inPounds.getByRole('row', { name: /^Conversion fx-1 \+£780.00 £780.00/ })).toBeTruthy()
  expect(inPounds.getByRole('row', { name: /^Reported Not in the statement No row in c.csv/ })).toBeTruthy()
  expect(inPounds.queryByText(/1,002/)).toBeNull()
  expect(within(screen.getByRole('region', { name: /^Cash in USD from/ })).getByRole('row', { name: /^Conversion fx-1 −\$1,002 \$3,998/ })).toBeTruthy()
  expect(screen.getAllByText('Cash in GBP differs from the statement').length).toBeGreaterThan(0)
})

test('blocked figures are marked provisional and a superseded run links to its replacement', async () => {
  const blocked = detail('r1', { data: 'BLOCKED', risk: 'PROVISIONAL', supersededBy: 'r2', exceptions: [cashBreak] })
  serve({ ...books, [at('r1')]: blocked, [at('r1/bridge')]: bridge })
  open('/books/a/runs/r1')
  await screen.findByText('Provisional figures.')
  expect(screen.getByRole('link', { name: 'Open the replacement' }).getAttribute('href')).toBe('/books/a/runs/r2')
})

test('a run without figures leaves the totals blank and offers no pages of figures', async () => {
  const invalid = detail('r1', {
    data: 'INVALID', risk: 'UNAVAILABLE', reason: 'Event fill-1 sells more than is held',
    openingValue: undefined, netFlow: undefined, closingValue: undefined, pnl: undefined,
  })
  serve({ ...books, [at('r1')]: invalid })
  open('/books/a/runs/r1/holdings')
  await screen.findByText('Event fill-1 sells more than is held')
  expect(document.body.textContent).not.toContain('£')
  expect(screen.queryByRole('link', { name: 'Holdings' })).toBeNull()
})

test('an all-cash book is not described as missing its positions', async () => {
  serve({ ...books, [at('r1')]: detail('r1'), [at('r1/bridge')]: bridge, [at('r1/holdings')]: { items: [] } })
  open('/books/a/runs/r1/holdings')
  await screen.findByText(/holds only cash/)
})

test('shocks are sent as fractions, and changing one marks the result stale', async () => {
  const server = serve({
    ...books, [at('r1')]: detail('r1'), [at('r1/bridge')]: bridge, [at('r1/risk')]: risk,
    'POST /v1/books/a/runs/r1/scenarios': async () => json(scenario('s1', '-0.3', '55.55'), 201),
  })
  open('/books/a/runs/r1/risk')
  const equity = await screen.findByLabelText(/^Equity prices, change in %/)
  expect((equity as HTMLInputElement).value).toBe('-20')
  await userEvent.clear(equity)
  await userEvent.type(equity, '-30')
  await userEvent.click(screen.getByRole('button', { name: 'Calculate' }))
  await screen.findByText('£55.55')
  const sent = server.requests.find((r) => r.method === 'POST')!
  expect(await sent.json()).toEqual({ equityShock: '-0.3', usdInGbpShock: '-0.05' })
  expect(screen.queryByText(/have changed since/)).toBeNull()

  await userEvent.type(equity, '5')
  expect(screen.getByText(/have changed since/)).toBeTruthy()
  await userEvent.clear(equity)
  expect((screen.getByRole('button', { name: 'Calculate' }) as HTMLButtonElement).disabled).toBe(true)
  // The official result did not move.
  expect(screen.getByText('£76.00')).toBeTruthy()
})

test('someone else assigning first is explained, and the comment being written survives', async () => {
  const exception = { exception: cashBreak, notes: [], assignees: ['ana', 'olga'], version: '"0"' }
  const server = serve({
    ...books, [at('r1')]: detail('r1', { data: 'BLOCKED', risk: 'PROVISIONAL', exceptions: [cashBreak] }),
    [at('r1/bridge')]: bridge, [at('r1/exceptions/x1')]: exception,
    [at('r1/cash')]: cashOf({
      currency: 'USD', opening: { amount: '10.00', file: 'o.csv', producingSystem: 's', source: { file: 'o.csv', row: 1, line: 2 } },
      expected: '10.00', difference: '1.00',
      reported: { amount: '9.00', file: 'c.csv', producingSystem: 's', source: { file: 'c.csv', row: 1, line: 2 } },
    }),
    [at('r1/cash/steps')]: { items: [] },
    'POST /v1/books/a/runs/r1/exceptions/x1/assignments': async () =>
      json({ code: 'EXCEPTION_CHANGED', message: 'm', traceId: 't' }, 412),
  })
  open('/books/a/runs/r1/breaks?exception=x1')
  await userEvent.type(await screen.findByLabelText('Comment', { selector: 'textarea' }), 'Half written')
  await userEvent.selectOptions(screen.getByLabelText('Assign to'), 'ana')
  server.all[at('r1/exceptions/x1')] = {
    ...exception, assignee: 'olga', version: '"1"',
    notes: [{ id: 'n', kind: 'ASSIGNMENT', actor: 'other', assignee: 'olga', recordedAt: '2025-01-05T09:00:00Z' }],
  }
  await userEvent.click(screen.getByRole('button', { name: 'Assign' }))
  await screen.findByText(/Someone added to this exception first/)
  await screen.findByText('Assigned it to olga')
  expect(server.requests.find((r) => r.method === 'POST')!.headers.get('If-Match')).toBe('"0"')
  expect((screen.getByLabelText('Comment', { selector: 'textarea' }) as HTMLTextAreaElement).value).toBe('Half written')
})

test('comparison rows show both values, the source rows, who and why', async () => {
  const revision = (id: string, n: number) => ({ ...run('ana'), id, revision: n })
  const imported = { ...waitingImport, importedBy: 'olga', reason: 'Late dividend' }
  serve({
    ...books, 'GET /v1/books/a/runs': { items: [revision('r2', 2)] },
    [at('r2/history')]: { items: [revision('r2', 2), revision('r1', 1)] },
    [at('r2/changes')]: {
      before: revision('r1', 1),
      after: { ...revision('r2', 2), timing: { ...timing, ingestionDelayText: '2 days 1 hour after the cutoff' } },
      beforeImport: waitingImport, afterImport: imported,
      inputs: [{
        role: 'CONTROL_CASH', session: '2025-01-03', key: 'USD', column: 'amount', before: '9.00', after: '10.00',
        beforeSource: { file: 'old.csv', row: 1, line: 2 }, afterSource: { file: 'new.csv', row: 1, line: 2 },
      }],
      policy: [], outputs: [{ name: 'pnl_gbp', before: '-1.00', after: '1.00', difference: '2.00' }],
    },
  })
  open('/books/a/history')
  await screen.findByRole('row', { name: /Control cash 2025-01-03, USD amount 9.00 10.00 old.csv row 1 new.csv row 1/ })
  expect(screen.getByRole('row', { name: /P&L in GBP −1.00 1.00 2.00/ })).toBeTruthy()
  expect(screen.getByText('Late dividend')).toBeTruthy()
  const [older, newer] = ['As calculated first, revision 1', 'Recalculated with corrected inputs, revision 2']
    .map((name) => screen.getByRole('region', { name }))
  expect([fact(older!, 'Delay'), fact(newer!, 'Delay')])
    .toEqual(['3 minutes 20 seconds after the cutoff', '2 days 1 hour after the cutoff'])
})

const fact = (within: HTMLElement, name: string) =>
  [...within.querySelectorAll('dt')].find((d) => d.textContent === name)?.nextElementSibling?.textContent
const DECLARED = 'Knowledge cutoff, declared by the source'

test('declared and recorded times are kept apart, to the last digit and with the server’s own words', async () => {
  serve({
    ...books, [at('r1')]: breaching('SUBMITTED'), [at('r1/bridge')]: bridge, [at('r1/reviews')]: underReview('v1'),
  })
  open('/books/a/runs/r1/review')
  await screen.findByText(/Atlas received these files 3 minutes 20 seconds after the cutoff\./)
  expect(screen.getByText(/does not show that the data was available by the cutoff/)).toBeTruthy()
  const strip = screen.getByLabelText('This run', { selector: 'dl' })
  expect(fact(strip, DECLARED)).toBe('2025-01-04 08:00:00 UTC')
  expect(fact(strip, 'Files received by Atlas')).toBe('2025-01-04 08:03:20.123456 UTC')
  expect(fact(strip, 'Delay')).toBe(timing.ingestionDelayText)
  expect(fact(strip, 'Calculated by Atlas')).toBe('2025-01-04 09:00:01 UTC')
})

test('a receipt that is not on record is called unavailable', async () => {
  serve({
    ...books, [at('r1')]: { ...breaching('SUBMITTED'), timing: { declaredCutoff: timing.declaredCutoff } },
    [at('r1/bridge')]: bridge, [at('r1/reviews')]: underReview('v1'),
  })
  open('/books/a/runs/r1/review')
  await screen.findByText(/Atlas has no record of when it received these files/)
  const strip = screen.getByLabelText('This run', { selector: 'dl' })
  expect([fact(strip, 'Files received by Atlas'), fact(strip, 'Delay')]).toEqual(['Not available', 'Not available'])
  expect(fact(strip, 'Calculated by Atlas')).toBe('Not calculated yet')
})

test('a slow answer for one run never appears under another', async () => {
  let late = (_: Response) => {}
  serve({
    ...books,
    [at('r1')]: detail('r1', { supersededBy: 'r2' }), [at('r2')]: detail('r2', { closingValue: '77.00' }),
    [at('r1/bridge')]: () => new Promise<Response>((resolve) => (late = resolve)),
    [at('r2/bridge')]: () => new Promise<Response>(() => {}),
  })
  open('/books/a/runs/r1')
  await userEvent.click(await screen.findByRole('link', { name: 'Open the replacement' }))
  await screen.findByText('£77.00')
  late(json(bridge))
  await new Promise((r) => setTimeout(r, 50))
  expect(screen.queryByText('−£10.01')).toBeNull()
  expect(screen.queryByText('£90.00')).toBeNull()
})

test('closing the drawer returns to the list, and sorting keeps the keyboard where it was', async () => {
  const holding = {
    instrumentId: 'I1', symbol: 'ONE', units: '5', priceUsd: '2', valueUsd: '10', valueGbp: '8.00', weightPct: '50.00',
    localDriversGbp: '0.00', overLimit: false, currency: 'USD', price: '2', value: '10',
  }
  const server = serve({
    ...books, [at('r1')]: detail('r1'), [at('r1/bridge')]: bridge, [at('r1/holdings')]: { items: [holding] },
    [at('r1/instruments/I1')]: () => new Promise<Response>(() => {}),
  })
  open('/books/a/runs/r1/holdings')
  await userEvent.click(await screen.findByRole('button', { name: 'ONE' }))
  await screen.findByRole('dialog', { name: 'I1' })
  await userEvent.click(screen.getByRole('button', { name: 'Close' }))
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  server.all[at('r1/holdings')] = () => new Promise<Response>(() => {})
  await userEvent.click(screen.getByRole('button', { name: 'Units' }))
  await screen.findByText('Loading holdings…')
  expect(screen.queryByText('ONE')).toBeNull()
  expect(document.activeElement?.textContent).toContain('Units')
  const asked = new URL(server.requests.at(-1)!.url).searchParams
  expect([asked.get('sort'), asked.get('descending')]).toEqual(['units', 'true'])
})

const breach = { id: 'x1', kind: 'WEIGHT', instrumentId: 'AAPL', actualPct: '75.73', limit: '0.75' }
const option = (action: string, allowed = true, message = '') =>
  ({ action, allowed, reasons: allowed ? [] : [{ code: 'NO', message }] })
const underReview = (version: string, changes = {}) => ({
  review: 'SUBMITTED', version: `"${version}"`, decisions: [option('APPROVE'), option('REJECT')],
  events: [{ id: 'e1', action: 'SUBMIT', actor: 'ana', acknowledgedBreachIds: [], decidedAt: '2025-01-05T09:00:00Z' }],
  ...changes,
})
const breaching = (review: string) => detail('r1', { risk: 'BREACH', review, exceptions: [breach] })
const approve = () => screen.getByRole<HTMLButtonElement>('button', { name: 'Approve' })

test('approval needs each breach acknowledged and a comment, and a stale one must be confirmed again', async () => {
  const post = 'POST /v1/books/a/runs/r1/reviews'
  const server = serve({
    ...books, [at('r1')]: breaching('SUBMITTED'), [at('r1/bridge')]: bridge, [at('r1/reviews')]: underReview('v1'),
    [post]: () => {
      server.all[at('r1/reviews')] = underReview('v2')
      return Promise.resolve(json({ code: 'REVIEW_CHANGED', message: 'Changed', traceId: 't', problems: [] }, 412))
    },
  })
  open('/books/a/runs/r1/review')
  const box = await screen.findByLabelText<HTMLInputElement>(/AAPL is 75.73%/)
  expect(approve().disabled).toBe(true)
  await userEvent.click(box)
  expect(approve().disabled).toBe(true)
  await userEvent.type(screen.getByLabelText('Comment'), 'Escalated')
  await userEvent.click(approve())
  await waitFor(() => expect(box.checked).toBe(false))
  expect(screen.getByRole('alert').textContent).toContain('Your decision was not recorded.')
  expect(approve().disabled).toBe(true)

  server.all[post] = () => {
    server.all[at('r1/reviews')] = underReview('v3', {
      review: 'APPROVED', decisions: [option('PUBLISH')],
      events: [{ ...underReview('').events[0], id: 'e2', action: 'APPROVE', acknowledgedBreachIds: ['x1'] }],
    })
    return Promise.resolve(json({ id: 'e2' }, 201))
  }
  await userEvent.click(box)
  await userEvent.click(approve())
  await screen.findByText('Approved. It can be published now.')
  expect(screen.queryByRole('alert')).toBeNull()
  const sent = server.requests.filter((r) => r.method === 'POST')
  expect(sent.map((r) => r.headers.get('If-Match'))).toEqual(['"v1"', '"v2"'])
  expect(await sent[1]!.json()).toEqual({ action: 'APPROVE', acknowledgedBreachIds: ['x1'], comment: 'Escalated' })
})

test('publishing after silence repeats the same request, and nothing is called published before the receipt', async () => {
  const server = serve({
    ...books, [at('r1')]: breaching('APPROVED'), [at('r1/bridge')]: bridge,
    [at('r1/reviews')]: underReview('v1', { review: 'APPROVED', decisions: [option('PUBLISH')] }),
    'POST /v1/books/a/runs/r1/publications': () => Promise.reject(new TypeError('offline')),
  })
  open('/books/a/runs/r1/review')
  await userEvent.click(await screen.findByRole('button', { name: 'Publish the report' }))
  await screen.findByText(/never recorded twice/)
  expect(screen.queryByText('Published report')).toBeNull()
  const publication = {
    id: 'p1', runId: 'r1', openingDate: '2025-01-02', closingDate: '2025-01-03', revision: 1, risk: 'BREACH',
    jsonSha256: 'j', htmlSha256: 'h', approvedBy: 'rita', publishedBy: 'rita', publishedAt: '2025-01-05T10:00:00Z',
    superseded: false, openingSuperseded: false, openingRejected: false, rulesReplaced: false, sessionRemoved: false,
  }
  server.all['POST /v1/books/a/runs/r1/publications'] = () => {
    server.all[at('r1/reviews')] = underReview('v2', { review: 'PUBLISHED', decisions: [], publication })
    return Promise.resolve(json(publication, 201))
  }
  await userEvent.click(screen.getByRole('button', { name: 'Try again' }))
  await screen.findByText('Published report')
  expect(screen.getByText('p1')).toBeTruthy()
  const sent = server.requests.filter((r) => r.method === 'POST').map((r) => r.headers.get('Idempotency-Key'))
  expect(sent).toHaveLength(2)
  expect(sent[0]).toBe(sent[1])
})

test('a disabled decision says why', async () => {
  serve({
    ...books, [at('r1')]: detail('r1'), [at('r1/bridge')]: bridge,
    [at('r1/reviews')]: underReview('v1', {
      review: 'DRAFT', decisions: [option('SUBMIT', false, 'A discrepancy is unresolved')], events: [],
    }),
  })
  open('/books/a/runs/r1/review')
  const submit = await screen.findByRole<HTMLButtonElement>('button', { name: 'Submit for review' })
  expect(submit.disabled).toBe(true)
  expect(document.getElementById(submit.getAttribute('aria-describedby')!)!.textContent).toBe('A discrepancy is unresolved')
})

test('a portfolio manager is taken to the published reports and asks for nothing else', async () => {
  const server = serve({
    'GET /v1/books': { items: [book('a', ['PORTFOLIO_MANAGER'])] }, 'GET /v1/books/a/publications': { items: [] },
  })
  open('/books/a/runs/r1')
  await screen.findByText('Nothing has been published for this book yet.')
  expect(screen.queryByText('Review queue')).toBeNull()
  expect(server.requests.map((r) => new URL(r.url).pathname)).toEqual(['/v1/me', '/v1/books', '/v1/books/a/publications'])
})

test('a late session is shown once, as an incident, and other alerts say what to do', async () => {
  const incident = (id: string, kind: string, changes = {}) => ({ id, kind, subject: id, openedAt: '2025-01-04T03:00:00Z', ...changes })
  serve({
    ...books, 'GET /v1/books/a/runs': { items: [] },
    'GET /v1/books/a/waiting': {
      missingSessions: ['2025-01-03'], imports: [],
      incidents: [
        incident('monday', 'REFUSED_INPUT'),
        incident('2025-01-03', 'MISSING_INPUT', { session: '2025-01-03' }),
        incident('r9', 'RUN_BLOCKED', { session: '2025-01-02', runId: 'r9' }),
      ],
      rateIncidents: [
        incident('m', 'RATE_MISSING', { session: '2025-01-06' }),
        incident('c', 'RATE_REPLACED', { session: '2025-01-07', runId: 'r8' }),
      ],
      instrumentIncidents: [incident('TICKER AAPL at XNAS, session 2025-01-03', 'INSTRUMENT_UNKNOWN')],
    },
  })
  open('/books/a/runs')
  await screen.findByText('The files for the session closing 2025-01-03 are late.')
  expect(screen.queryByText(/Nothing has been imported for/)).toBeNull()
  expect(screen.queryByText(/no session is missing/)).toBeNull()
  expect(screen.getByText(/inbox folder “monday” was refused/)).toBeTruthy()
  expect(screen.getByText('There is no exchange rate for 2025-01-06.')).toBeTruthy()
  expect(screen.getByText('Unknown instrument: TICKER AAPL at XNAS, session 2025-01-03.')).toBeTruthy()
  expect(screen.getByRole('link', { name: /2025-01-07 used an exchange rate that was changed/ }).getAttribute('href')).toBe('/books/a/runs/r8')
  expect(screen.getByRole('link', { name: /2025-01-02 is blocked/ }).getAttribute('href')).toBe('/books/a/runs/r9')
})

test('a reviewer is told of a policy that the cutoff leaves out', async () => {
  serve({
    ...books, [at('r1')]: breaching('SUBMITTED'), [at('r1/bridge')]: bridge,
    [at('r1/reviews')]: underReview('v1', { laterPolicy: 'mandate version 2, recorded 2025-01-04T08:30:00Z' }),
  })
  open('/books/a/runs/r1/review')
  expect((await screen.findByText('A later policy exists.')).parentElement!.textContent).toContain('mandate version 2')
})

test('a run of a date that is no longer a session has no action, and refused imports are explained', async () => {
  serve({
    ...books,
    'GET /v1/books/a/runs': { items: [{ ...run('ana'), manifestId: 'm1', openingSuperseded: true, sessionRemoved: true }] },
    'GET /v1/books/a/waiting': {
      missingSessions: [], imports: [],
      incidents: ['IMPORT_REFUSED', 'RULES_REPLACED', 'OPENING_SUPERSEDED', 'IMPORT_WAITING'].map((kind) => ({
        id: kind, kind, subject: kind, session: '2025-01-06', openedAt: '2025-01-07T03:00:00Z',
      })),
      rateIncidents: [], instrumentIncidents: [],
    },
  })
  open('/books/a/runs')
  await screen.findByText('No longer a session')
  expect(screen.queryByRole('button', { name: /^Recalculate/ })).toBeNull()
  expect(screen.getByText(/scheduled import closing 2025-01-06 cannot be calculated/)).toBeTruthy()
  expect(screen.getByText(/session closing 2025-01-06 was replaced/)).toBeTruthy()
  expect(screen.getByText(/session closing 2025-01-06 opens from a close that has changed/)).toBeTruthy()
  expect(screen.getByText(/Nobody has calculated the import closing 2025-01-06/)).toBeTruthy()
})

test('a waiting import of a date that is no longer a session cannot be calculated', async () => {
  serve({
    ...books,
    'GET /v1/books/a/runs': { items: [] },
    'GET /v1/books/a/waiting': { missingSessions: [], incidents: [], rateIncidents: [], instrumentIncidents: [], imports: [{ ...waitingImport, sessionRemoved: true }] },
  })
  open('/books/a/runs')
  await screen.findByText('No longer a session')
  expect(screen.getByText('Nothing to do')).toBeTruthy()
  expect(screen.queryByRole('button', { name: /^Calculate/ })).toBeNull()
})

test('a published report of a date that is no longer a session is not called current', async () => {
  const report = {
    id: 'p1', runId: 'r1', openingDate: '2025-01-03', closingDate: '2025-01-06', revision: 1, risk: 'CLEAR',
    jsonSha256: 'j', htmlSha256: 'h', approvedBy: 'rita', publishedBy: 'rita', publishedAt: '2025-01-07T10:00:00Z',
    superseded: false, openingSuperseded: false, openingRejected: false, rulesReplaced: false, sessionRemoved: true,
  }
  serve({ ...books, 'GET /v1/books/a/publications': { items: [report] } })
  open('/books/a/published')
  await screen.findByText('No longer a session')
  expect(screen.queryByText('Current')).toBeNull()
  expect(screen.getByRole('link', { name: /^Open to print/ })).toBeTruthy()
})

test('a failed refresh of the book list keeps the page and what was typed', async () => {
  const server = serve({
    ...books, [at('r1')]: breaching('SUBMITTED'), [at('r1/bridge')]: bridge, [at('r1/reviews')]: underReview('v1'),
  })
  open('/books/a/runs/r1/review')
  await userEvent.type(await screen.findByLabelText('Comment'), 'A long explanation')
  const working = server.all['GET /v1/books']
  server.all['GET /v1/books'] = () =>
    Promise.resolve(json({ code: 'X', message: 'Down', traceId: 't', problems: [] }, 400))
  window.dispatchEvent(new Event('visibilitychange'))
  expect((await screen.findByRole('alert')).textContent).toContain('Down')
  expect(screen.getByLabelText<HTMLTextAreaElement>('Comment').value).toBe('A long explanation')
  server.all['GET /v1/books'] = working
  await userEvent.click(screen.getByRole('button', { name: 'Try again' }))
  await waitFor(() => expect(screen.queryByRole('alert')).toBeNull())
  expect(screen.getByLabelText<HTMLTextAreaElement>('Comment').value).toBe('A long explanation')
})

test('a published report that is out of date says why', async () => {
  const report = {
    id: 'p1', runId: 'r1', openingDate: '2025-01-03', closingDate: '2025-01-06', revision: 1, risk: 'CLEAR',
    jsonSha256: 'j', htmlSha256: 'h', approvedBy: 'rita', publishedBy: 'rita', publishedAt: '2025-01-07T10:00:00Z',
    superseded: false, sessionRemoved: false, openingSuperseded: true, openingRejected: false, rulesReplaced: false,
  }
  serve({
    ...books,
    'GET /v1/books/a/publications': {
      items: [report, { ...report, id: 'p2', openingSuperseded: false, openingRejected: false, rulesReplaced: true }],
    },
  })
  open('/books/a/published')
  expect(await screen.findAllByText('Out of date')).toHaveLength(2)
  expect(screen.getByText(/An earlier session was corrected or/)).toBeTruthy()
  expect(screen.getByText(/policy or calendar was replaced/)).toBeTruthy()
  expect(screen.queryByText('Current')).toBeNull()
})

test('a reviewer is told that an earlier revision was rejected, and why, until this one is approved', async () => {
  const earlierRejection = {
    runId: 'r0', revision: 1, actor: 'sam', comment: 'The price is wrong', decidedAt: '2025-01-05T09:00:00Z',
  }
  const show = (review: string) => {
    serve({
      ...books, [at('r1')]: detail('r1', { review }), [at('r1/bridge')]: bridge,
      [at('r1/reviews')]: underReview('v1', { review, earlierRejection }),
    })
    open('/books/a/runs/r1/review')
  }
  show('SUBMITTED')
  expect(await screen.findByText('This session was rejected before.')).toBeTruthy()
  expect(screen.getByText('The price is wrong')).toBeTruthy()
  expect(screen.getByRole('link', { name: 'revision 1' }).getAttribute('href')).toBe('/books/a/runs/r0/review')
  cleanup()
  show('APPROVED')
  await screen.findByText('Decision history')
  expect(screen.queryByText('This session was rejected before.')).toBeNull()
})

test('a session that opens from a rejected one says so everywhere, and one not reviewed yet is only a notice', async () => {
  const rejected = { openingRejected: true, risk: 'CLEAR', review: 'APPROVED' }
  const server = serve({
    ...books, [at('r1')]: detail('r1', rejected), [at('r1/bridge')]: bridge,
    [at('r1/reviews')]: underReview('v1', { openingUnreviewed: true }),
    'GET /v1/books/a/runs': { items: [{ ...run('ana'), openingRejected: true }] },
    'GET /v1/books/a/waiting': { missingSessions: [], imports: [], incidents: [], rateIncidents: [], instrumentIncidents: [] },
    'GET /v1/books/a/publications': {
      items: [{
        id: 'p1', runId: 'r1', openingDate: '2025-01-03', closingDate: '2025-01-06', revision: 1, risk: 'CLEAR',
        jsonSha256: 'j', htmlSha256: 'h', approvedBy: 'rita', publishedBy: 'rita', publishedAt: '2025-01-07T10:00:00Z',
        superseded: false, sessionRemoved: false, openingSuperseded: false, openingRejected: true, rulesReplaced: false,
      }],
    },
  })
  open('/books/a/runs/r1/review')
  await screen.findByText('Opens from a rejected session.')
  expect(screen.queryByText('The session before this one has not been approved.')).toBeNull()
  cleanup()
  open('/books/a/runs')
  await screen.findByText('Rejected')
  cleanup()
  open('/books/a/published')
  await screen.findByText('Out of date')
  expect(screen.getByText(/An earlier session was rejected/)).toBeTruthy()
  cleanup()
  server.all[at('r1')] = detail('r1', { risk: 'CLEAR', review: 'SUBMITTED' })
  open('/books/a/runs/r1/review')
  await screen.findByText('The session before this one has not been approved.')
  expect(approve().disabled).toBe(true) // Only for want of a comment.
  await userEvent.type(screen.getByLabelText('Comment'), 'Fine')
  expect(approve().disabled).toBe(false)
})

test('the files of a session are added one by one, and a taken place is replaced only on purpose', async () => {
  const file = (changes = {}) => ({
    id: 'f1', name: 'old.csv', sha256: 'x', uploadedBy: 'ana', receivedAt: '2027-01-01T10:00:00Z', complete: false, ...changes,
  })
  const session = (version: string, activity?: object, ready = false) => ({
    openingDate: '2025-01-02', closingDate: '2025-01-03', version, ready, checked: false,
    sources: [{ name: 'Order desk', roles: ['ACTIVITY'] }, { name: 'Bank', roles: ['CONTROL_CASH'] }],
    places: [{ role: 'ACTIVITY', session: '2025-01-03', importName: 'activity-2025-01-03.csv', file: activity }],
  })
  const workspace = '/v1/books/a/workspaces'
  const server = serve({
    'GET /v1/books': { items: [book('a', ['OPERATIONS'])] },
    [`GET ${workspace}`]: { next: '2025-01-03', open: [] },
    [`GET ${workspace}/2025-01-03`]: session('"1"', file()),
    [`POST ${workspace}/2025-01-03/files`]: async () => json({ code: 'PLACE_TAKEN', message: 'There is a file already', traceId: 't' }, 409),
    [`PUT ${workspace}/2025-01-03/files/f1`]: session('"2"', file({ producingSystem: 'Order desk', rowCount: 0 })),
  })
  open('/books/a/data')
  await userEvent.click(await screen.findByRole('button', { name: '2025-01-03, next' }))
  expect((await screen.findByRole('row', { name: /^Activity/ })).textContent).toContain('Needs details')
  expect(screen.getByRole('button', { name: 'Check this session' })).toHaveProperty('disabled', true)
  expect(screen.getByText('1 file needs details.')).toBeTruthy()

  // Nothing is filled in, and what is left empty is not sent.
  const form = within(screen.getByRole('form', { name: 'Activity, 2025-01-03' }))
  expect(form.getByLabelText('Rows, as the source states them')).toHaveProperty('value', '')
  await userEvent.type(form.getByLabelText('Source'), 'Order desk')
  await userEvent.type(form.getByLabelText('Rows, as the source states them'), '0')
  await userEvent.click(form.getByRole('button', { name: 'Save details' }))
  await waitFor(() => expect(server.requests.some((r) => r.method === 'PUT')).toBe(true))
  const put = server.requests.find((r) => r.method === 'PUT')!
  expect(put.headers.get('If-Match')).toBe('"1"')
  expect(await put.json()).toEqual({ producingSystem: 'Order desk', rowCount: 0, complete: false, confirmComplete: false })

  await userEvent.upload(screen.getByLabelText('CSV files'), new File(['x'], 'new.csv'))
  const refused = within(await screen.findByRole('region', { name: 'Not added: new.csv' }))
  expect(refused.getByRole('alert').textContent).toContain('There is a file already')
  await userEvent.selectOptions(refused.getByLabelText('Use new.csv as'), 'Activity, 2025-01-03, instead of old.csv')
  await userEvent.click(refused.getByRole('button', { name: 'Use it' }))
  await waitFor(() => expect(server.requests.filter((r) => r.method === 'POST')).toHaveLength(2))
  const posts = server.requests.filter((r) => r.method === 'POST')
  expect(new URL(posts[1]!.url).search).toBe('?role=ACTIVITY&roleSession=2025-01-03&replaces=f1')
  expect(posts[1]!.headers.get('Idempotency-Key')).not.toBe(posts[0]!.headers.get('Idempotency-Key'))
})

test('loading session files needs the Operations role', async () => {
  const server = serve({ 'GET /v1/books': { items: [book('a', ['ANALYST'])] } })
  open('/books/a/data')
  await screen.findByText('Loading files needs the Operations role on this book.')
  expect(server.requests.some((r) => r.url.includes('workspaces'))).toBe(false)
  expect(screen.queryByRole('link', { name: 'Session files' })).toBeNull()
})

test('a list that was still loading when the calculation was requested is asked for again', async () => {
  let asked = 0
  serve({
    ...books,
    'GET /v1/books/a/waiting': { missingSessions: [], incidents: [], rateIncidents: [], instrumentIncidents: [], imports: [waitingImport] },
    'GET /v1/books/a/runs': () => (++asked === 1 ? new Promise<Response>(() => {}) : json({ items: [run('the new run')] })),
    'POST /v1/books/a/runs': async () => json({ id: 'r2' }, 202),
  })
  open('/books/a/runs')
  await userEvent.click(await screen.findByRole('button', { name: /^Calculate/ }))
  await screen.findByText('the new run')
})

test('a person can answer for a file whose source does not say that it is complete', async () => {
  const workspace = '/v1/books/a/workspaces'
  const session = (version: string, file: object, ready: boolean) => ({
    openingDate: '2025-01-02', closingDate: '2025-01-03', version, ready, checked: false, sources: [],
    places: [{ role: 'ACTIVITY', session: '2025-01-03', importName: 'activity-2025-01-03.csv',
      file: { id: 'f1', name: 'a.csv', sha256: 'x', uploadedBy: 'ana', receivedAt: '2027-01-01T10:00:00Z', complete: false, ...file } }],
  })
  const server = serve({
    'GET /v1/books': { items: [book('a', ['OPERATIONS'])] },
    [`GET ${workspace}`]: { open: [] },
    [`GET ${workspace}/2025-01-03`]: session('"1"', { producingSystem: 'Desk' }, false),
    [`PUT ${workspace}/2025-01-03/files/f1`]: session('"2"', { producingSystem: 'Desk', completeConfirmedBy: 'olga' }, true),
  })
  open('/books/a/data?session=2025-01-03')
  const form = within(await screen.findByRole('form', { name: 'Activity, 2025-01-03' }))
  for (const choice of form.getAllByRole('radio')) expect(choice).toHaveProperty('checked', false)
  await userEvent.click(form.getByLabelText(/I have checked it/))
  await userEvent.click(form.getByRole('button', { name: 'Save details' }))
  await waitFor(() => expect(screen.getByRole('row', { name: /^Activity/ }).textContent).toContain('Ready'))
  expect(await server.requests.find((r) => r.method === 'PUT')!.json())
    .toEqual({ producingSystem: 'Desk', complete: false, confirmComplete: true })
  expect(screen.getByRole('button', { name: 'Check this session' })).toHaveProperty('disabled', false)
  expect(screen.getByLabelText(/olga has checked it/)).toHaveProperty('checked', true)
})

test('a reviewer sees what the sources did not state', async () => {
  const unstated = [
    { role: 'CONTROL_CASH', session: '2025-01-03', exportTime: true, rowCount: false, completeConfirmedBy: 'olga' },
    { role: 'ACTIVITY', session: '2025-01-03', exportTime: false, rowCount: true },
  ]
  serve({ ...books, [at('r1')]: detail('r1', { unstated }), [at('r1/bridge')]: bridge })
  open('/books/a/runs/r1')
  const fact = (await screen.findByText('Not stated by the source')).parentElement!
  const lines = within(fact).getAllByRole('listitem').map((l) => l.textContent)
  expect(lines).toEqual([
    'When it was exported, so it may have been too early: Control cash 2025-01-03.',
    'How many rows it has, so a missing one might not be noticed: Activity 2025-01-03.',
    'That it is complete. olga confirmed it instead: Control cash 2025-01-03.',
  ])
})

test('an export in another layout shows what was sent beside what was read, and holds the session back', async () => {
  const workspace = '/v1/books/a/workspaces'
  const file = {
    id: 'f1', name: 'Download.csv', sha256: 'x', uploadedBy: 'olga', receivedAt: '2025-01-04T08:00:00Z',
    producingSystem: 'Broker', complete: true, reading: { mapping: 'broker/1', rowsSent: 3, rowsRejected: 1, current: true, instruments: [] },
  }
  const session = {
    openingDate: '2025-01-02', closingDate: '2025-01-03', version: '"v1"', ready: false, checked: false, sources: [], mappings: [],
    places: [{ role: 'ACTIVITY', session: '2025-01-03', importName: 'activity-2025-01-03.csv', file }],
  }
  const server = serve({
    'GET /v1/books': { items: [book('a', ['OPERATIONS'])] }, [`GET ${workspace}`]: { open: [] }, [`GET ${workspace}/2025-01-03`]: session,
    [`GET ${workspace}/2025-01-03/files/f1/reading`]: {
      mapping: 'broker/1', source: 'Broker', originalColumns: ['Side', 'Charge', 'Note'], unusedColumns: ['Charge'],
      columns: ['type', 'amount'], rowsSent: 3, rowsRejected: 1, rowsSkipped: 1, rowsMade: 3,
      rows: [
        { row: 1, line: 2, cells: ['Div', '', 'n'], made: [{ values: ['INCOME', '10'] }, { values: ['TAX', '-3'] }], causes: [] },
        { row: 2, line: 3, cells: ['Spin', '7', ''], made: [], causes: [{ column: 'Side', message: 'No rule covers it' }] },
        { row: 3, line: 4, cells: ['Total'], made: [], causes: [], skipped: 'Total' },
      ],
    },
  })
  open('/books/a/data?session=2025-01-03')
  const rows = within(await screen.findByRole('table', { name: /first rows, and all that were rejected/ })).getAllByRole('row')
  expect(rows[1]!.textContent).toBe('2Side DivNote ntype INCOMEamount 10type TAXamount -3')
  expect(rows[2]!.textContent).toBe('3Side SpinCharge 7Rejected. Side: No rule covers it.')
  expect(rows[3]!.textContent).toBe('4TotalPassed over: Total')
  expect(screen.getByText('Columns that nobody uses: Charge.')).toBeTruthy()
  expect(screen.getByText('1 of 3 rows could not be read.')).toBeTruthy()
  expect(screen.getByText('1 file could not be read in full.')).toBeTruthy()
  expect(screen.getByText('Rows rejected')).toBeTruthy()
  expect((screen.getByRole('button', { name: 'Check this session' }) as HTMLButtonElement).disabled).toBe(true)
  const source = within(screen.getByRole('form', { name: 'Activity, 2025-01-03', hidden: true })).getByLabelText('Source') as HTMLInputElement
  expect(source.readOnly).toBe(true)
  expect(server.requests.filter((r) => r.url.endsWith('/reading'))).toHaveLength(1)
})

test('a file that fits several mappings waits for a person to choose one', async () => {
  const workspace = '/v1/books/a/workspaces'
  const append = vi.spyOn(FormData.prototype, 'append')
  let posts = 0
  serve({
    'GET /v1/books': { items: [book('a', ['OPERATIONS'])] }, [`GET ${workspace}`]: { open: [] },
    [`GET ${workspace}/2025-01-03`]: {
      openingDate: '2025-01-02', closingDate: '2025-01-03', version: '"v1"', ready: false, checked: false, sources: [],
      mappings: ['one', 'two', 'other'].map((name) => ({ name, version: '1', source: 'Broker', role: 'ACTIVITY' })),
      places: [{ role: 'ACTIVITY', session: '2025-01-03', importName: 'activity-2025-01-03.csv' }],
    },
    [`POST ${workspace}/2025-01-03/files`]: () => {
      posts += 1
      return posts === 1
        ? json({ code: 'MAPPING_UNCLEAR', message: 'Several mappings fit this file: one, two', traceId: 't' }, 422)
        : json({ fileId: 'f' }, 201)
    },
  })
  open('/books/a/data?session=2025-01-03')
  await userEvent.upload(await screen.findByLabelText('CSV files'), new File(['x'], 'x.csv'))
  const refused = within(await screen.findByRole('region', { name: 'Not added: x.csv' }))
  expect(refused.queryByRole('button', { name: /^other/ })).toBeNull()
  await userEvent.click(refused.getByRole('button', { name: 'two, activity of Broker' }))
  await waitFor(() => expect(posts).toBe(2))
  expect(append.mock.calls.filter(([name]) => name === 'mapping')).toEqual([['mapping', 'two']])
  append.mockRestore()
})

test('a row behind a figure leads to the row of the export it was made from', async () => {
  serve({
    ...books, [at('r1')]: detail('r1'), [at('r1/bridge')]: bridge,
    [at('r1/source-row')]: (r: Request) => json(new URL(r.url).searchParams.get('row') === '2' ? {
      file: 'activity.csv', role: 'ACTIVITY', session: '2025-01-03', producingSystem: 'Broker', row: 2, line: 3,
      values: [{ column: 'units', value: '-5' }, { column: 'amount', value: '' }],
      original: { file: 'Download.csv', mapping: 'broker/1', row: 4, line: 9, values: [{ column: 'Side', value: 'Sell' }] },
    } : {}),
  })
  open('/books/a/runs/r1/source?file=activity.csv&row=2')
  expect(await screen.findByRole('row', { name: 'Side Sell' })).toBeTruthy()
  expect(screen.getByRole('heading', { name: 'As it was sent: Download.csv, line 9' })).toBeTruthy()
  expect(screen.getByRole('row', { name: 'units -5' })).toBeTruthy()
  expect(screen.getByRole('row', { name: 'amount Empty' })).toBeTruthy()
  expect(screen.getByText(/with the mapping broker\/1/)).toBeTruthy()
})

const version = (v: string, extra = {}) => ({
  name: 'cash', version: v, source: 'Bank', role: 'OPENING_CASH', editedBy: 'olga', editedAt: '2025-01-04T08:00:00Z', active: false, ...extra,
})
const cashFields = [
  { name: 'as_of', kind: 'DATE', choices: [], optional: false }, { name: 'currency', kind: 'TEXT', choices: [], optional: false },
  { name: 'amount', kind: 'NUMBER', choices: [], optional: false }, { name: 'basis', kind: 'TEXT', choices: ['TRADE_DATE', 'SETTLED'], optional: false },
]
const mappingList = (items: unknown[], mayChange = true) => ({
  items, mayChange, sources: [{ name: 'Bank', roles: ['OPENING_CASH'] }], inputs: [{ role: 'OPENING_CASH', fields: cashFields }],
})
const cashMapping = (pattern = 'yyyy-MM-dd') => JSON.stringify({
  mapping_id: 'cash', version: '1', source: 'Bank', role: 'OPENING_CASH', detect: ['Day'],
  format: { delimiter: ',', encoding: 'UTF-8', header_row: 1, decimal: '.' },
  columns: { as_of: { from: 'Day', pattern }, currency: { constant: 'USD' }, amount: { from: 'Balance' }, basis: { constant: 'TRADE_DATE' } },
})
const sampleColumns = [{ name: 'Day', values: ['2025-01-03'], more: false }, { name: 'Balance', values: ['5'], more: false }]
const readingOf = (rejected = 0) => ({
  mapping: 'cash/1', source: 'Bank', originalColumns: ['Day', 'Balance'], unusedColumns: [], columns: cashFields.map((f) => f.name),
  rowsSent: 2, rowsRejected: rejected, rowsSkipped: 0, rowsMade: 2 - rejected, rows: [],
})
const operations = { 'GET /v1/me': { subject: 'olga' }, 'GET /v1/books': { items: [book('a', ['OPERATIONS'])] } }
const exportFile = () => new File(['Day,Balance'], 'cash.csv')

test('the author cannot activate a mapping, and another person only with a sample that is read in full', async () => {
  const server = serve({
    ...operations,
    'GET /v1/books/a/mappings': mappingList([version('2'), version('1', { active: true, activatedBy: 'ana', activatedAt: '2025-01-04T09:00:00Z' })]),
    'GET /v1/books/a/mappings/cash/2': { version: version('2'), definition: cashMapping('dd/MM/yyyy'), mayChange: true },
    'GET /v1/books/a/mappings/cash/1': { version: version('1'), definition: cashMapping(), mayChange: true },
    'POST /v1/books/a/mappings/tests': { columns: sampleColumns, rows: 1, reading: readingOf(1) },
    'POST /v1/books/a/mappings/cash/2/activations': () => Promise.resolve(json({ code: 'MAPPING_CHANGED', message: 'Another version has been activated since you looked', traceId: 't' }, 412)),
  })
  open('/books/a/mappings/cash/2')
  await screen.findByText('You wrote this version, so somebody else has to activate it.')
  const changed = await screen.findByRole('row', { name: 'As of Column Day, written as dd/MM/yyyy Column Day, written as yyyy-MM-dd' })
  expect(changed.className).toBe('selected')
  expect(screen.queryByRole('button', { name: /^Activate/ })).toBeNull()
  cleanup()

  server.all['GET /v1/me'] = { subject: 'oscar' }
  open('/books/a/mappings/cash/2')
  await userEvent.type(await screen.findByLabelText('Evidence'), 'Note 4')
  const button = screen.getByRole('button', { name: 'Activate version 2' }) as HTMLButtonElement
  expect(button.disabled).toBe(true)
  await userEvent.upload(screen.getByLabelText('Sample export'), exportFile())
  await screen.findByText('The mapping cannot be activated with this sample.')
  expect(button.disabled).toBe(true)
  server.all['POST /v1/books/a/mappings/tests'] = { columns: sampleColumns, rows: 1, reading: readingOf() }
  await userEvent.upload(screen.getByLabelText('Sample export'), exportFile())
  await waitFor(() => expect(button.disabled).toBe(false))
  await userEvent.click(button)
  await waitFor(() => expect(server.requests.some((r) => r.url.endsWith('/activations?replaces=1'))).toBe(true))
})

test('without the role on every book mappings can be read and not changed', async () => {
  serve({ ...operations, 'GET /v1/books/a/mappings': mappingList([version('1')], false),
    'GET /v1/books/a/mappings/cash/1': { version: version('1', { editedBy: 'ana' }), definition: cashMapping(), mayChange: false } })
  open('/books/a/mappings')
  await userEvent.click(await screen.findByRole('link', { name: 'cash, version 1' }))
  await screen.findByText(/needs the Operations role on all of them/)
  expect(screen.queryByRole('link', { name: /Change it/ })).toBeNull()
  expect(screen.queryByRole('button', { name: /Activate/ })).toBeNull()
  cleanup()
  open('/books/a/mappings/new')
  await screen.findByText(/needs the Operations role on all of them/)
  expect(screen.queryByLabelText('Sample export')).toBeNull()
})

test('a result for an older rule is hidden, and a taken version becomes the next one', async () => {
  let answer = (_: Response) => {}
  const server = serve({
    ...operations,
    'GET /v1/books/a/mappings': mappingList([version('1')]),
    'GET /v1/books/a/mappings/cash/1': { version: version('1'), definition: cashMapping(), mayChange: true },
    'POST /v1/books/a/mappings/tests': { columns: sampleColumns, rows: 1, reading: readingOf() },
    'POST /v1/books/a/mappings': () => {
      server.all['GET /v1/books/a/mappings'] = mappingList([version('2', { editedBy: 'ana' }), version('1')])
      return Promise.resolve(json({ code: 'VERSION_TAKEN', message: 'Somebody has saved this version in the meantime', traceId: 't' }, 409))
    },
  })
  open('/books/a/mappings/cash/1/change')
  const save = await screen.findByRole('button', { name: 'Save version 2' }) as HTMLButtonElement
  await screen.findByText('Nothing has changed.')
  await userEvent.upload(screen.getByLabelText('Sample export'), exportFile())
  await screen.findByText(/2 rows sent, 2 made/)
  expect(save.disabled).toBe(true)
  server.all['POST /v1/books/a/mappings/tests'] = () => new Promise<Response>((resolve) => (answer = resolve))
  await userEvent.selectOptions(screen.getByRole('combobox', { name: 'Amount: sign' }), 'NEGATIVE')
  expect(screen.queryByText(/2 rows sent, 2 made/)).toBeNull()
  expect(save.disabled).toBe(true)
  await new Promise((r) => setTimeout(r, 600))
  answer(json({ columns: sampleColumns, rows: 1, reading: readingOf(1) }))
  await screen.findByText('1 of 2 rows could not be read.')
  await userEvent.click(save)
  await screen.findByRole('button', { name: 'Save version 3' })
  await screen.findByRole('link', { name: 'Open the version that is there now' })

  const confirm = vi.fn(() => false)
  vi.stubGlobal('confirm', confirm)
  await userEvent.click(screen.getByRole('link', { name: 'Import' }))
  expect(confirm).toHaveBeenCalledOnce()
  expect(screen.getByRole('heading', { name: 'Change cash' })).toBeTruthy()
})

const seen = (rate: string, version = 1, recordedAt = '2025-01-03T15:16:00Z') => ({ rate, version, recordedAt })
const ratesPage = (changes = {}) => ({
  provider: 'ECB', currencies: ['GBP', 'USD'], firstDay: '2025-01-01', from: '2024-12-31', to: '2025-01-06',
  lastDownload: { plannedAt: '2025-01-06T15:15:00Z', state: 'SUCCEEDED', attempts: 1 },
  days: [
    { day: '2025-01-06', state: 'NOT_DUE', rates: [] },
    { day: '2025-01-04', state: 'CLOSED', rates: [] },
    {
      day: '2025-01-03', state: 'PUBLISHED', rates: [
        { currency: 'GBP', current: seen('0.82993'), replaced: [] },
        {
          currency: 'USD', current: seen('1.0301', 3, '2025-01-06T15:16:00Z'),
          replaced: [seen('1.0299'), seen('1.0300', 2, '2025-01-04T15:16:00Z')],
        },
      ],
    },
    { day: '2025-01-02', state: 'MISSING', rates: [{ currency: 'GBP', current: seen('0.83118'), replaced: [] }] },
    { day: '2024-12-31', state: 'NOT_COLLECTED', rates: [] },
  ],
  ...changes,
})

test('every day has its rates or says why there is none, and a changed rate shows what it was', async () => {
  const server = serve({ ...books, 'GET /v1/books/a/rates': ratesPage() })
  open('/books/a/rates?to=2025-01-06')
  const rows = within(await screen.findByRole('region', { name: 'Exchange rates from 2024-12-31 to 2025-01-06' })).getAllByRole('row')
  expect(rows.map((r) => r.textContent)).toEqual([
    'DayGBP for 1 EURUSD for 1 EURState',
    '2025-01-06––Not published yet',
    '2025-01-04––Closed, no rate',
    '2025-01-030.829931.0301ChangedReceived 2025-01-03 15:16 UTCUSD was 1.0299 until 2025-01-04 15:16 UTCUSD was 1.0300 until 2025-01-06 15:16 UTC',
    '2025-01-020.83118–Missing',
    '2024-12-31––Not collected',
  ])
  expect(screen.getByText(/Source: European Central Bank/)).toBeTruthy()
  expect(screen.queryByText(/latest download/)).toBeNull()
  expect(new URL(server.requests.at(-1)!.url).search).toBe('?to=2025-01-06')
  expect(screen.getByRole('link', { name: 'Earlier' }).getAttribute('href')).toContain('to=2024-12-30')
  await userEvent.click(screen.getByRole('link', { name: 'Latest' }))
  await waitFor(() => expect(new URL(server.requests.at(-1)!.url).search).toBe(''))
})

test('a download that failed says so, and one that is turned off is not a fault', async () => {
  const lastDownload = { plannedAt: '2025-01-06T15:15:00Z', state: 'FAILED', attempts: 3, error: 'Answered with status 503' }
  const server = serve({ ...books, 'GET /v1/books/a/rates': ratesPage({ lastDownload }) })
  open('/books/a/rates')
  expect((await screen.findByText('The latest download did not work.')).parentElement!.textContent).toContain('Answered with status 503')
  cleanup()
  server.all['GET /v1/books/a/rates'] = ratesPage({ lastDownload, firstDay: undefined })
  open('/books/a/rates')
  await screen.findByText(/is not downloading rates for this organisation/)
  expect(screen.queryByText('The latest download did not work.')).toBeNull()
})

test('a run that used a rate which was changed says which, in the list and on its page', async () => {
  serve({
    ...books, 'GET /v1/books/a/runs': { items: [{ ...run('ana'), rateReplaced: true }] },
    'GET /v1/books/a/waiting': { missingSessions: [], imports: [], incidents: [], rateIncidents: [], instrumentIncidents: [] },
    [at('r1')]: detail('r1', { replacedRates: [{ day: '2025-01-03', currency: 'USD', used: '1.0299', now: '1.0300', changedAt: '2025-01-06T15:16:00Z' }] }),
    [at('r1/bridge')]: bridge,
  })
  open('/books/a/runs')
  await screen.findByText('Rate changed')
  cleanup()
  open('/books/a/runs/r1')
  const notice = (await screen.findByText('Exchange rate changed.')).parentElement!
  expect(notice.textContent).toContain('This run used 1.0299 USD for 1 EUR on 2025-01-03')
  expect(notice.textContent).toContain('changed it to 1.0300')
})

const named = (value: string, from: string, to?: string) => ({ scheme: 'TICKER', value, venue: 'XNAS', validFrom: from, validTo: to })
const instrumentVersion = (v: number, extra = {}) => ({
  version: v, name: 'Apple', assetClass: 'EQUITY', issuer: 'Apple Inc.', country: 'US',
  listings: [{ venue: 'XNAS', currency: 'USD', priceUnit: 'USD', primary: true }],
  identifiers: [named('OLDX', '2000-01-01')], proposedBy: 'olga', proposedAt: '2025-01-04T08:00:00Z', ...extra,
})
const confirmed = { confirmedBy: 'oscar', confirmedAt: '2025-01-04T09:00:00Z', evidence: 'Note 1' }
const unknownName = { scheme: 'TICKER', value: 'NEWX', venue: 'XNAS', day: '2025-01-03', session: '2025-01-03', file: 'Custody.csv', found: false }
const instrumentList = (items: unknown[], extra = {}) => ({ items, unknown: [], sources: ['Broker'], mayChange: true, ...extra })
const LIST = '/v1/books/a/instruments'

test('a name that nobody knows leads to the instrument it belongs to, and the change keeps the version that was seen', async () => {
  const server = serve({
    ...operations,
    [`GET ${LIST}`]: instrumentList([{ instrumentId: 'apple', current: instrumentVersion(3, confirmed) }], { unknown: [unknownName, { ...unknownName, value: 'KNWN', found: true }] }),
    [`GET ${LIST}/apple`]: { instrumentId: 'apple', versions: [instrumentVersion(3, confirmed)], mayChange: true },
    [`POST ${LIST}`]: instrumentVersion(4),
  })
  open('/books/a/instruments')
  expect((await screen.findByRole('link', { name: 'Known now. Read the file again' })).getAttribute('href')).toBe('/books/a/data?session=2025-01-03')
  await userEvent.click(screen.getByRole('link', { name: 'Say which instrument it is' }))
  await screen.findByRole('heading', { name: 'Ticker NEWX at XNAS' })
  expect((screen.getByLabelText('Identifier 1: value') as HTMLInputElement).value).toBe('NEWX')
  await userEvent.type(screen.getByLabelText('Instrument that Atlas knows'), 'apple')
  await userEvent.click(screen.getByRole('link', { name: 'Add it to Apple' }))
  await screen.findByRole('heading', { name: 'Change apple' })
  expect((await screen.findByLabelText('ID in Atlas') as HTMLInputElement).readOnly).toBe(true)
  await userEvent.type(screen.getByLabelText('Identifier 1: last day, if it ended'), '2025-01-02')
  await userEvent.type(screen.getByLabelText('Identifier 2: first day'), '2025-01-03')
  await userEvent.click(screen.getByRole('button', { name: 'Propose it' }))
  await waitFor(() => expect(server.requests.some((r) => r.method === 'POST')).toBe(true))
  expect(await server.requests.find((r) => r.method === 'POST')!.json()).toEqual({
    instrumentId: 'apple', name: 'Apple', assetClass: 'EQUITY', issuer: 'Apple Inc.', country: 'US', replaces: 3,
    listings: [{ venue: 'XNAS', currency: 'USD', priceUnit: 'USD', primary: true }],
    identifiers: [named('OLDX', '2000-01-01', '2025-01-02'), named('NEWX', '2025-01-03')],
  })
})

test('a proposal is shown beside what is in use, and only another person can confirm it', async () => {
  const versions = [instrumentVersion(2, { identifiers: [named('OLDX', '2000-01-01', '2025-01-02'), named('NEWX', '2025-01-03')] }), instrumentVersion(1, confirmed)]
  const server = serve({
    ...operations, [`GET ${LIST}/apple`]: { instrumentId: 'apple', versions, mayChange: true },
    [`POST ${LIST}/apple/2/confirmations`]: () => Promise.resolve(json({ code: 'INSTRUMENT_CHANGED', message: 'Somebody proposed a later version', traceId: 't' }, 412)),
  })
  open('/books/a/instruments/apple')
  const old = await screen.findByRole('row', { name: 'Ticker OLDX at XNAS from 2000-01-01 to 2025-01-02 from 2000-01-01' })
  expect(old.className).toBe('selected')
  expect(screen.getByRole('row', { name: 'Ticker NEWX at XNAS from 2025-01-03 Not there' }).className).toBe('selected')
  expect(screen.getByRole('row', { name: 'Name Apple The same' }).className).toBe('')
  expect(screen.getByText('You proposed this, so somebody else has to confirm it.')).toBeTruthy()
  expect(screen.queryByRole('button', { name: /^Confirm/ })).toBeNull()
  cleanup()

  server.all['GET /v1/me'] = { subject: 'oscar' }
  open('/books/a/instruments/apple')
  const button = (await screen.findByRole('button', { name: 'Confirm version 2' })) as HTMLButtonElement
  expect(button.disabled).toBe(true)
  await userEvent.type(screen.getByLabelText('Evidence'), 'Notice 7')
  await userEvent.click(button)
  await screen.findByText(/Somebody proposed a later version/)
  expect(await server.requests.find((r) => r.method === 'POST')!.json()).toEqual({ evidence: 'Notice 7' })
  await waitFor(() => expect(server.requests.filter((r) => r.method === 'GET' && r.url.endsWith('/apple')).length).toBeGreaterThan(2))
})

test('without the role on every book instruments can be searched and not changed', async () => {
  serve({
    ...operations,
    [`GET ${LIST}`]: instrumentList([
      { instrumentId: 'apple', current: instrumentVersion(1, confirmed) },
      { instrumentId: 'other', proposed: instrumentVersion(1, { name: 'Other', issuer: 'Other plc', identifiers: [named('OTHR', '2000-01-01')] }) },
    ], { mayChange: false, unknown: [unknownName] }),
    [`GET ${LIST}/apple`]: { instrumentId: 'apple', versions: [instrumentVersion(1)], mayChange: false },
  })
  open('/books/a/instruments')
  await userEvent.type(await screen.findByLabelText('Search by name, issuer or identifier'), 'plc othr')
  expect(screen.getByText(/^1 of 2/)).toBeTruthy()
  expect(screen.queryByRole('link', { name: 'apple' })).toBeNull()
  expect(screen.queryByRole('link', { name: 'Propose an instrument' })).toBeNull()
  expect(screen.getByText('Waits for somebody who may change instruments')).toBeTruthy()
  cleanup()
  open('/books/a/instruments/apple')
  await screen.findByRole('row', { name: 'Issuer Apple Inc.' })
  expect(screen.queryByRole('link', { name: 'Propose a change' })).toBeNull()
  expect(screen.queryByRole('heading', { name: 'Confirm it' })).toBeNull()
  cleanup()
  open('/books/a/instruments/new')
  await screen.findByText(/Changing them needs the Operations role on all of them/)
  expect(screen.queryByRole('button', { name: 'Propose it' })).toBeNull()
})

test('a file that was read with something older is read again with the state of the session', async () => {
  const session = '/v1/books/a/workspaces/2025-01-03'
  const file = (current: boolean) => ({
    id: 'f1', name: 'Download.csv', sha256: 'x', uploadedBy: 'olga', receivedAt: '2025-01-04T08:00:00Z', producingSystem: 'Broker', complete: true,
    reading: { mapping: 'broker/1', rowsSent: 1, rowsRejected: 0, current, instruments: current ? ['apple/2'] : ['apple/1'] },
  })
  const state = (current: boolean) => ({
    openingDate: '2025-01-02', closingDate: '2025-01-03', version: current ? '"v2"' : '"v1"', ready: current, checked: false, sources: [], mappings: [],
    places: [{ role: 'CONTROL_POSITIONS', session: '2025-01-03', importName: 'control-positions-2025-01-03.csv', file: file(current) }],
  })
  const server = serve({
    ...operations, 'GET /v1/books/a/workspaces': { open: [] }, [`GET ${session}`]: state(false),
    [`GET ${session}/files/f1/reading`]: { mapping: 'broker/1', source: 'Broker', originalColumns: [], unusedColumns: [], columns: [], rowsSent: 1, rowsRejected: 0, rowsSkipped: 0, rowsMade: 1, rows: [] },
    [`POST ${session}/files/f1/reading`]: () => { server.all[`GET ${session}`] = state(true); return Promise.resolve(json(state(true))) },
  })
  open('/books/a/data?session=2025-01-03')
  expect((await screen.findByRole('alert')).textContent).toBe('The mapping or an instrument has changed since. Read the file again.')
  expect(screen.getByText('Instruments found: apple/1.')).toBeTruthy()
  await userEvent.click(screen.getByRole('button', { name: 'Read again: Control positions, 2025-01-03' }))
  await screen.findByText('Instruments found: apple/2.')
  expect(server.requests.find((r) => r.method === 'POST')!.headers.get('If-Match')).toBe('"v1"')
  expect(screen.queryByRole('button', { name: /^Read again/ })).toBeNull()
})
