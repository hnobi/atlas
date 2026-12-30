import { QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, expect, test, vi } from 'vitest'
import { App } from './App'
import type { Batch } from './api/client'
import { BatchRows } from './pages/ImportPage'
import { createQueryClient } from './session'

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const status = { attention: 0, waitingImports: 0, missingSessions: 0 }
const book = (id: string, roles = ['ANALYST']) => ({
  id, name: `Book ${id}`, organisation: 'Org', currency: 'GBP', revision: 3, roles, status,
})
const run = (submittedBy: string) => ({
  id: submittedBy, openingDate: '2025-01-02', closingDate: '2025-01-03', knowledgeCutoff: '2025-01-04T08:00:00Z',
  revision: 1, job: 'SUCCEEDED', data: 'BLOCKED', risk: 'PROVISIONAL', openingSuperseded: false,
  recordedAt: '2025-01-04T09:00:00Z', submittedBy,
})
const waitingImport = {
  manifestId: 'm1', openingDate: '2025-01-02', closingDate: '2025-01-03', knowledgeCutoff: '2025-01-04T08:00:00Z',
  importedBy: 'olga', receivedAt: '2025-01-04T09:00:00Z', runSuperseded: false,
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
    'GET /v1/books/a/waiting': { missingSessions: [], imports: [] },
    'GET /v1/books/b/waiting': { missingSessions: [], imports: [] },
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
    'GET /v1/books/a/waiting': { missingSessions: [], imports: [] },
    'GET /v1/books/b/waiting': { missingSessions: [], imports: [] },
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
    'GET /v1/books/a/waiting': { missingSessions: [], imports: [] },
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
    'GET /v1/books/a/waiting': { missingSessions: [], imports: [] },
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
    'GET /v1/books/a/waiting': { missingSessions: [], imports: [waitingImport] },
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
    'GET /v1/books/a/waiting': { missingSessions: ['2025-01-07'], imports: [waitingImport] },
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
    'GET /v1/books/a/waiting': { missingSessions: [], imports: [waitingImport] },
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
    basis: ['SETTLED'], rowsDeclared: 2, rowsRead: 2, rowsAccepted: 1, rowsRejected: 1, columns: ['currency', 'basis'],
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
