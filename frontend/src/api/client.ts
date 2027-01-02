import createClient from 'openapi-fetch'
import type { components, paths } from './schema'

type Schemas = components['schemas']
export type Book = Schemas['BookView']
export type Run = Schemas['RunRow']
export type Import = Schemas['ImportView']
export type Preview = Schemas['PreviewView']
export type Batch = Schemas['PreviewBatch']
export type Problem = Schemas['ProblemView']
export type RunDetail = Schemas['RunView']
export type Money = Schemas['MoneyView']
export type Exception = Schemas['ExceptionView']
export type Bridge = Schemas['Bridge']
export type Driver = Schemas['Driver']
export type Source = Schemas['Source']
export type Stated = Schemas['Stated']
export type Cash = Schemas['Cash']
export type CashStep = Schemas['CashStep']
export type Holding = Schemas['Holding']
export type Instrument = Schemas['InstrumentTrace']
export type Quote = Schemas['Quote']
export type Investigation = Schemas['InvestigationView']
export type Risk = Schemas['Risk']
export type Scenario = Schemas['ScenarioView']
export type Changes = Schemas['ChangesView']
export type Cell = Schemas['Cell']
export type Figure = Schemas['Figure']
export type Incident = Schemas['IncidentView']
export type Review = Schemas['ReviewView']
export type Decision = Schemas['DecisionView']
export type Publication = Schemas['PublicationView']
export type Sessions = Schemas['SessionsView']
export type SessionFiles = Schemas['SessionFilesView']
export type SessionPlace = Schemas['SessionPlaceView']
export type SessionFile = Schemas['SessionFileView']
export type Statement = Schemas['DeclarationBody']
export type NamedValue = Schemas['NamedValue']
export type Mappings = Schemas['MappingsView']
export type MappingVersion = Schemas['MappingVersionView']
export type MappingField = Schemas['FieldView']
export type MappingTest = Schemas['MappingTestView']
export type SampleColumn = Schemas['SampleColumnView']
export type Reading = Schemas['ReadingView']
export type RateIncident = Schemas['RateIncidentView']
export type RateDay = Schemas['RateDayView']
export type Rates = Schemas['RatesView']
export type InstrumentIncident = Schemas['InstrumentIncidentView']
export type Instruments = Schemas['InstrumentsView']
export type InstrumentItem = Schemas['InstrumentItemView']
export type InstrumentVersion = Schemas['InstrumentVersionView']
export type InstrumentHistory = Schemas['InstrumentView']
export type InstrumentBody = Schemas['InstrumentBody']
export type UnknownInstrument = Schemas['UnknownInstrumentView']
type ErrorBody = Schemas['ErrorView']

/** A refusal from the server. Status 0 means no answer arrived, so the outcome is unknown. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
    readonly traceId?: string,
    readonly problems: Problem[] = [],
  ) {
    super(message)
  }
}

const TIMEOUT_MS = 60_000

function csrfToken(): string {
  const cookie = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))
  return decodeURIComponent(cookie?.slice('XSRF-TOKEN='.length) ?? '')
}

const client = createClient<paths>({
  baseUrl: window.location.origin,
  // Looked up on every call, so a test can replace it.
  fetch: (request) => globalThis.fetch(request),
})

client.use({
  onRequest({ request }) {
    if (request.method !== 'GET') {
      request.headers.set('X-XSRF-TOKEN', csrfToken())
    }
    return request
  },
})

async function answer<T>(call: Promise<{ data?: T; error?: ErrorBody; response: Response }>): Promise<T> {
  let result
  try {
    result = await call
  } catch (e) {
    if (e instanceof DOMException && e.name === 'AbortError') throw e
    throw new ApiError(0, 'NO_ANSWER', 'The server did not answer')
  }
  if (result.response.ok && result.data !== undefined) return result.data
  const error = result.error
  throw new ApiError(
    result.response.status,
    error?.code ?? 'UNKNOWN',
    error?.message ?? 'The server gave an answer that could not be read',
    error?.traceId,
    error?.problems,
  )
}

/** One file for a session. Place and mapping are only named if the file does not tell, or another one is replaced. */
export interface NewFile {
  key: string
  file: File
  producingSystem?: string
  exportedAt?: string
  place?: Pick<SessionPlace, 'role' | 'session'>
  mapping?: string
  replaces?: string
}

function fileForm(added: NewFile): FormData {
  const data = new FormData()
  data.append('file', added.file, added.file.name)
  if (added.producingSystem) data.append('producingSystem', added.producingSystem)
  if (added.exportedAt) data.append('exportedAt', added.exportedAt)
  if (added.mapping) data.append('mapping', added.mapping)
  return data
}

function parts(file: File, texts: Record<string, string>): FormData {
  const data = new FormData()
  data.append('file', file, file.name)
  for (const [name, text] of Object.entries(texts)) data.append(name, text)
  return data
}

/** The files of one set, and the key that makes repeating its import safe. */
export interface FileSet {
  key: string
  manifest: File
  files: File[]
}

function form(set: FileSet, reason = ''): FormData {
  const data = new FormData()
  data.append('manifest', set.manifest, set.manifest.name)
  set.files.forEach((f) => data.append('files', f, f.name))
  if (reason) data.append('reason', reason)
  return data
}

// The generated type describes the parts of the form as text. The serialiser below sends the real files.
const upload = (set: FileSet, reason?: string) => ({
  body: { manifest: '', files: [] as string[] },
  bodySerializer: () => form(set, reason),
  signal: AbortSignal.timeout(TIMEOUT_MS),
})

export interface RunFilter {
  job?: Run['job']
  data?: Run['data']
  risk?: Run['risk']
  review?: Run['review']
  from?: string
  to?: string
  submittedBy?: string
  current: boolean
}

export interface HoldingOrder {
  sort: 'value' | 'units' | 'contribution' | 'instrument'
  descending: boolean
}

export const api = {
  me: (signal: AbortSignal) => answer(client.GET('/v1/me', { signal })),

  books: (signal: AbortSignal) => answer(client.GET('/v1/books', { signal })),

  waiting: (bookId: string, signal: AbortSignal) =>
    answer(client.GET('/v1/books/{bookId}/waiting', { params: { path: { bookId } }, signal })),

  runs: (bookId: string, filter: RunFilter, cursor: string | undefined, signal: AbortSignal) =>
    answer(
      client.GET('/v1/books/{bookId}/runs', {
        params: { path: { bookId }, query: { ...filter, order: 'attention', cursor } },
        signal,
      }),
    ),

  importOf: (bookId: string, manifestId: string, signal: AbortSignal) =>
    answer(
      client.GET('/v1/books/{bookId}/manifests/{manifestId}', {
        params: { path: { bookId, manifestId } },
        signal,
      }),
    ),

  preview: (bookId: string, set: FileSet) =>
    answer(
      client.POST('/v1/books/{bookId}/manifests/preview', {
        params: { path: { bookId }, header: { 'Idempotency-Key': crypto.randomUUID() } },
        ...upload(set),
      }),
    ),

  importSet: (bookId: string, set: FileSet, reason: string) =>
    answer(
      client.POST('/v1/books/{bookId}/manifests', {
        params: { path: { bookId }, header: { 'Idempotency-Key': set.key } },
        ...upload(set, reason),
      }),
    ),

  sessionsToCollect: (bookId: string, signal: AbortSignal) =>
    answer(client.GET('/v1/books/{bookId}/workspaces', { params: { path: { bookId } }, signal })),

  sessionFiles: (bookId: string, session: string, signal?: AbortSignal) =>
    answer(client.GET('/v1/books/{bookId}/workspaces/{session}', { params: { path: { bookId, session } }, signal })),

  addFile: (bookId: string, session: string, added: NewFile) =>
    answer(
      client.POST('/v1/books/{bookId}/workspaces/{session}/files', {
        params: {
          path: { bookId, session },
          header: { 'Idempotency-Key': added.key },
          query: { role: added.place?.role, roleSession: added.place?.session, replaces: added.replaces },
        },
        body: { file: '' },
        bodySerializer: () => fileForm(added),
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  reading: (bookId: string, session: string, fileId: string, signal: AbortSignal) =>
    answer(
      client.GET('/v1/books/{bookId}/workspaces/{session}/files/{fileId}/reading', {
        params: { path: { bookId, session, fileId } },
        signal,
      }),
    ),

  /** With the mapping and the instruments of today. The file stays as it arrived. */
  readAgain: (bookId: string, session: string, fileId: string, version: string) =>
    answer(
      client.POST('/v1/books/{bookId}/workspaces/{session}/files/{fileId}/reading', {
        params: { path: { bookId, session, fileId }, header: { 'Idempotency-Key': crypto.randomUUID(), 'If-Match': version } },
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  instruments: (bookId: string, signal: AbortSignal) =>
    answer(client.GET('/v1/books/{bookId}/instruments', { params: { path: { bookId } }, signal })),

  knownInstrument: (bookId: string, instrumentId: string, signal: AbortSignal) =>
    answer(client.GET('/v1/books/{bookId}/instruments/{instrumentId}', { params: { path: { bookId, instrumentId } }, signal })),

  proposeInstrument: (bookId: string, body: InstrumentBody) =>
    answer(
      client.POST('/v1/books/{bookId}/instruments', {
        params: { path: { bookId }, header: { 'Idempotency-Key': crypto.randomUUID() } },
        body,
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  confirmInstrument: (bookId: string, instrumentId: string, version: number, evidence: string) =>
    answer(
      client.POST('/v1/books/{bookId}/instruments/{instrumentId}/{version}/confirmations', {
        params: { path: { bookId, instrumentId, version }, header: { 'Idempotency-Key': crypto.randomUUID() } },
        body: { evidence },
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  /** A month up to and with this day, or up to today. */
  rates: (bookId: string, to: string | undefined, signal: AbortSignal) =>
    answer(client.GET('/v1/books/{bookId}/rates', { params: { path: { bookId }, query: { to } }, signal })),

  mappings: (bookId: string, signal: AbortSignal) =>
    answer(client.GET('/v1/books/{bookId}/mappings', { params: { path: { bookId } }, signal })),

  mapping: (bookId: string, name: string, version: string, signal: AbortSignal) =>
    answer(client.GET('/v1/books/{bookId}/mappings/{name}/{version}', { params: { path: { bookId, name, version } }, signal })),

  /** Stores nothing. */
  testMapping: (bookId: string, file: File, definition: string, signal: AbortSignal) =>
    answer(
      client.POST('/v1/books/{bookId}/mappings/tests', {
        params: { path: { bookId }, header: { 'Idempotency-Key': crypto.randomUUID() } },
        body: { file: '', definition },
        bodySerializer: () => parts(file, { definition }),
        signal,
      }),
    ),

  saveMapping: (bookId: string, definition: string) =>
    answer(
      client.POST('/v1/books/{bookId}/mappings', {
        params: { path: { bookId }, header: { 'Idempotency-Key': crypto.randomUUID() } },
        body: { definition },
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  /** Replaces is the version in use that the person was looking at. */
  activateMapping: (bookId: string, mapping: MappingVersion, replaces: string | undefined, file: File, evidence: string) =>
    answer(
      client.POST('/v1/books/{bookId}/mappings/{name}/{version}/activations', {
        params: {
          path: { bookId, name: mapping.name, version: mapping.version },
          header: { 'Idempotency-Key': crypto.randomUUID() },
          query: { replaces },
        },
        body: { file: '', evidence },
        bodySerializer: () => parts(file, { evidence }),
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  sourceRow: (bookId: string, runId: string, file: string, row: number, signal: AbortSignal) =>
    answer(
      client.GET('/v1/books/{bookId}/runs/{runId}/source-row', {
        params: { path: { bookId, runId }, query: { file, row } },
        signal,
      }),
    ),

  /** The version is that of the session the person was looking at, here and below. */
  stateFile: (bookId: string, session: string, fileId: string, version: string, body: Statement) =>
    answer(
      client.PUT('/v1/books/{bookId}/workspaces/{session}/files/{fileId}', {
        params: { path: { bookId, session, fileId }, header: { 'If-Match': version } },
        body,
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  removeFile: (bookId: string, session: string, fileId: string, version: string) =>
    answer(
      client.DELETE('/v1/books/{bookId}/workspaces/{session}/files/{fileId}', {
        params: { path: { bookId, session, fileId }, header: { 'If-Match': version } },
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  checkSession: (bookId: string, session: string, version: string) =>
    answer(
      client.POST('/v1/books/{bookId}/workspaces/{session}/checks', {
        params: {
          path: { bookId, session },
          header: { 'Idempotency-Key': crypto.randomUUID(), 'If-Match': version },
        },
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  confirmSession: (bookId: string, session: string, key: string, version: string, reason: string) =>
    answer(
      client.POST('/v1/books/{bookId}/workspaces/{session}/confirmations', {
        params: { path: { bookId, session }, header: { 'Idempotency-Key': key, 'If-Match': version } },
        body: { reason: reason || undefined },
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  submit: (bookId: string, key: string, body: Schemas['RunBody']) =>
    answer(
      client.POST('/v1/books/{bookId}/runs', {
        params: { path: { bookId }, header: { 'Idempotency-Key': key } },
        body,
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  run: (bookId: string, runId: string, signal: AbortSignal) =>
    answer(client.GET('/v1/books/{bookId}/runs/{runId}', { params: { path: { bookId, runId } }, signal })),

  bridge: (bookId: string, runId: string, signal: AbortSignal) =>
    answer(client.GET('/v1/books/{bookId}/runs/{runId}/bridge', { params: { path: { bookId, runId } }, signal })),

  cash: (bookId: string, runId: string, signal: AbortSignal) =>
    answer(client.GET('/v1/books/{bookId}/runs/{runId}/cash', { params: { path: { bookId, runId } }, signal })),

  lines: (bookId: string, runId: string, driver: string, cursor: string | undefined, signal: AbortSignal) =>
    answer(
      client.GET('/v1/books/{bookId}/runs/{runId}/bridge/lines', {
        params: { path: { bookId, runId }, query: { driver, cursor } },
        signal,
      }),
    ),

  cashSteps: (bookId: string, runId: string, cursor: string | undefined, signal: AbortSignal) =>
    answer(
      client.GET('/v1/books/{bookId}/runs/{runId}/cash/steps', {
        params: { path: { bookId, runId }, query: { cursor } },
        signal,
      }),
    ),

  risk: (bookId: string, runId: string, signal: AbortSignal) =>
    answer(client.GET('/v1/books/{bookId}/runs/{runId}/risk', { params: { path: { bookId, runId } }, signal })),

  holdings: (bookId: string, runId: string, order: HoldingOrder, cursor: string | undefined, signal: AbortSignal) =>
    answer(
      client.GET('/v1/books/{bookId}/runs/{runId}/holdings', {
        params: { path: { bookId, runId }, query: { ...order, cursor } },
        signal,
      }),
    ),

  instrument: (bookId: string, runId: string, instrumentId: string, signal: AbortSignal) =>
    answer(
      client.GET('/v1/books/{bookId}/runs/{runId}/instruments/{instrumentId}', {
        params: { path: { bookId, runId, instrumentId } },
        signal,
      }),
    ),

  investigation: (bookId: string, runId: string, exceptionId: string, signal: AbortSignal) =>
    answer(
      client.GET('/v1/books/{bookId}/runs/{runId}/exceptions/{exceptionId}', {
        params: { path: { bookId, runId, exceptionId } },
        signal,
      }),
    ),

  comment: (bookId: string, runId: string, exceptionId: string, key: string, text: string) =>
    answer(
      client.POST('/v1/books/{bookId}/runs/{runId}/exceptions/{exceptionId}/comments', {
        params: { path: { bookId, runId, exceptionId }, header: { 'Idempotency-Key': key } },
        body: { text },
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  /** The version is that of the exception the person was looking at. No assignee hands it back. */
  assign: (bookId: string, runId: string, exceptionId: string, key: string, version: string, assignee?: string) =>
    answer(
      client.POST('/v1/books/{bookId}/runs/{runId}/exceptions/{exceptionId}/assignments', {
        params: {
          path: { bookId, runId, exceptionId },
          header: { 'Idempotency-Key': key, 'If-Match': version },
        },
        body: { assignee },
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  createScenario: (bookId: string, runId: string, key: string, body: Schemas['ScenarioBody']) =>
    answer(
      client.POST('/v1/books/{bookId}/runs/{runId}/scenarios', {
        params: { path: { bookId, runId }, header: { 'Idempotency-Key': key } },
        body,
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  scenario: (bookId: string, runId: string, scenarioId: string, signal: AbortSignal) =>
    answer(
      client.GET('/v1/books/{bookId}/runs/{runId}/scenarios/{scenarioId}', {
        params: { path: { bookId, runId, scenarioId } },
        signal,
      }),
    ),

  revisions: (bookId: string, runId: string, signal: AbortSignal) =>
    answer(client.GET('/v1/books/{bookId}/runs/{runId}/history', { params: { path: { bookId, runId } }, signal })),

  /** The newest 100. An older session is reached from its run. */
  sessions: (bookId: string, signal: AbortSignal) =>
    answer(
      client.GET('/v1/books/{bookId}/runs', {
        params: { path: { bookId }, query: { current: true, order: 'newest', limit: 100 } },
        signal,
      }),
    ),

  changes: (bookId: string, before: string, after: string, signal: AbortSignal) =>
    answer(
      client.GET('/v1/books/{bookId}/runs/{runId}/changes', {
        params: { path: { bookId, runId: after }, query: { since: before } },
        signal,
      }),
    ),

  reviews: (bookId: string, runId: string, signal: AbortSignal) =>
    answer(client.GET('/v1/books/{bookId}/runs/{runId}/reviews', { params: { path: { bookId, runId } }, signal })),

  /** The version is that of the review the person was looking at. */
  decide: (bookId: string, runId: string, key: string, version: string, body: Schemas['ReviewBody']) =>
    answer(
      client.POST('/v1/books/{bookId}/runs/{runId}/reviews', {
        params: { path: { bookId, runId }, header: { 'Idempotency-Key': key, 'If-Match': version } },
        body,
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  publish: (bookId: string, runId: string, key: string, version: string) =>
    answer(
      client.POST('/v1/books/{bookId}/runs/{runId}/publications', {
        params: { path: { bookId, runId }, header: { 'Idempotency-Key': key, 'If-Match': version } },
        signal: AbortSignal.timeout(TIMEOUT_MS),
      }),
    ),

  publications: (bookId: string, cursor: string | undefined, signal: AbortSignal) =>
    answer(
      client.GET('/v1/books/{bookId}/publications', {
        params: { path: { bookId }, query: { cursor: cursor === undefined ? undefined : Number(cursor) } },
        signal,
      }),
    ),

  signOut: async () => {
    // Not part of the documented API, and it answers with an empty body.
    const response = await fetch('/logout', { method: 'POST', headers: { 'X-XSRF-TOKEN': csrfToken() } })
    if (!response.ok) throw new ApiError(response.status, 'SIGN_OUT_FAILED', 'You are still signed in')
  },
}
