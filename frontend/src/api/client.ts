import createClient from 'openapi-fetch'
import type { components, paths } from './schema'

type Schemas = components['schemas']
export type Book = Schemas['BookView']
export type Run = Schemas['RunRow']
export type Import = Schemas['ImportView']
export type Preview = Schemas['PreviewView']
export type Batch = Schemas['PreviewBatch']
export type Problem = Schemas['ProblemView']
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

/** The files of one set, and the key that makes repeating its import safe. */
export interface FileSet {
  key: string
  manifest: File
  files: File[]
}

function form(set: FileSet): FormData {
  const data = new FormData()
  data.append('manifest', set.manifest, set.manifest.name)
  set.files.forEach((f) => data.append('files', f, f.name))
  return data
}

// The generated type describes the parts of the form as text. The serialiser below sends the real files.
const upload = (set: FileSet) => ({
  body: { manifest: '', files: [] as string[] },
  bodySerializer: () => form(set),
  signal: AbortSignal.timeout(TIMEOUT_MS),
})

export interface RunFilter {
  job?: Run['job']
  data?: Run['data']
  risk?: Run['risk']
  from?: string
  to?: string
  submittedBy?: string
  current: boolean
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

  importSet: (bookId: string, set: FileSet) =>
    answer(
      client.POST('/v1/books/{bookId}/manifests', {
        params: { path: { bookId }, header: { 'Idempotency-Key': set.key } },
        ...upload(set),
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

  signOut: async () => {
    // Not part of the documented API, and it answers with an empty body.
    const response = await fetch('/logout', { method: 'POST', headers: { 'X-XSRF-TOKEN': csrfToken() } })
    if (!response.ok) throw new ApiError(response.status, 'SIGN_OUT_FAILED', 'You are still signed in')
  },
}
