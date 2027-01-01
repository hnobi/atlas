import { MutationCache, QueryCache, QueryClient } from '@tanstack/react-query'
import { createContext, useContext } from 'react'
import { ApiError } from './api/client'

/**
 * Server data lives in memory only. When the session ends everything is dropped at once, so the next person
 * at this screen sees nothing of the last one's.
 */
export function createQueryClient(): QueryClient {
  const ended = (error: Error) => {
    if (error instanceof ApiError && error.status === 401) endSession(client)
  }
  const client: QueryClient = new QueryClient({
    queryCache: new QueryCache({ onError: ended }),
    mutationCache: new MutationCache({ onError: ended }),
    defaultOptions: {
      queries: {
        // A refusal will not change by asking again. No answer might.
        retry: (count, error) => count < 2 && error instanceof ApiError && (error.status === 0 || error.status >= 500),
      },
    },
  })
  return client
}

/** The schedule changes things while nobody clicks, so the open lists look again this often. */
export const WATCH_MS = 60_000

export const ME = ['me']

export function endSession(client: QueryClient) {
  void client.cancelQueries()
  client.removeQueries({ predicate: (q) => q.queryKey[0] !== ME[0] })
  client.setQueryData(ME, null)
}

/** The signed-in person. Part of every query key, so one person's data can never answer for another. */
export const Subject = createContext('')
export const useSubject = () => useContext(Subject)

export const keys = {
  books: (subject: string) => [subject, 'books'],
  book: (subject: string, bookId: string) => [subject, 'book', bookId],
  session: (subject: string, bookId: string, session: string) => [subject, 'book', bookId, 'session', session],
  run: (subject: string, bookId: string, runId: string) => [subject, 'book', bookId, 'run', runId],
}
