import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link, Navigate, NavLink, Outlet, Route, Routes, useMatch, useNavigate, useOutletContext, useParams } from 'react-router'
import { api, ApiError, type Book } from './api/client'
import { BooksPage } from './pages/BooksPage'
import { BreaksPage } from './pages/BreaksPage'
import { DataPage } from './pages/DataPage'
import { HistoryPage } from './pages/HistoryPage'
import { HoldingsPage } from './pages/HoldingsPage'
import { ImportPage } from './pages/ImportPage'
import { InstrumentForm } from './pages/InstrumentForm'
import { InstrumentPage } from './pages/InstrumentPage'
import { InstrumentsPage } from './pages/InstrumentsPage'
import { MappingEditor } from './pages/MappingEditor'
import { MappingPage } from './pages/MappingPage'
import { MappingsPage } from './pages/MappingsPage'
import { PublishedPage } from './pages/PublishedPage'
import { RatesPage } from './pages/RatesPage'
import { ReviewPage } from './pages/ReviewPage'
import { RiskPage } from './pages/RiskPage'
import { RunLayout } from './pages/RunLayout'
import { RunPage } from './pages/RunPage'
import { RunsPage } from './pages/RunsPage'
import { SourceRowPage } from './pages/SourceRowPage'
import { endSession, keys, ME, WATCH_MS, Subject, useSubject } from './session'
import { Failure, Loading, PageTitle } from './ui'

export function App() {
  const me = useQuery({
    queryKey: ME,
    queryFn: async ({ signal }) => {
      try {
        return await api.me(signal)
      } catch (e) {
        if (e instanceof ApiError && e.status === 401) return null
        throw e
      }
    },
  })
  if (me.data === null) return <SignIn />
  if (me.data === undefined) {
    return (
      <main id="main">
        {me.isError ? <Failure error={me.error} onRetry={() => void me.refetch()} /> : <Loading what="Atlas" />}
      </main>
    )
  }
  return (
    // The key discards every page's state if someone else signed in from another tab.
    <Subject key={me.data.subject} value={me.data.subject}>
      <Routes>
        <Route element={<Shell />}>
          <Route index element={<Navigate to="/books" replace />} />
          <Route path="books" element={<BooksPage />} />
          <Route path="books/:bookId" element={<BookLayout />}>
            <Route index element={<Navigate to="runs" replace />} />
            <Route path="published" element={<PublishedPage />} />
            <Route path="runs" element={<RunsPage />} />
            <Route path="runs/:runId" element={<RunLayout />}>
              <Route index element={<RunPage />} />
              <Route path="holdings" element={<HoldingsPage />} />
              <Route path="breaks" element={<BreaksPage />} />
              <Route path="risk" element={<RiskPage />} />
              <Route path="review" element={<ReviewPage />} />
              <Route path="source" element={<SourceRowPage />} />
            </Route>
            <Route path="history" element={<HistoryPage />} />
            <Route path="rates" element={<RatesPage />} />
            <Route path="data" element={<DataPage />} />
            <Route path="mappings" element={<MappingsPage />} />
            <Route path="mappings/new" element={<MappingEditor key="new" />} />
            <Route path="mappings/:name/:version" element={<MappingPage />} />
            <Route path="mappings/:name/:version/change" element={<MappingEditor key="change" />} />
            <Route path="instruments" element={<InstrumentsPage />} />
            <Route path="instruments/new" element={<InstrumentForm key="new" />} />
            <Route path="instruments/:instrumentId" element={<InstrumentPage />} />
            <Route path="instruments/:instrumentId/change" element={<InstrumentForm key="change" />} />
            <Route path="imports" element={<ImportPage />} />
          </Route>
          <Route path="*" element={<NotFound what="page" />} />
        </Route>
      </Routes>
    </Subject>
  )
}

function SignIn() {
  return (
    <main id="main" className="sign-in">
      <PageTitle>Sign in</PageTitle>
      <p>You are signed out, so nothing is shown here.</p>
      {/* A plain link: signing in leaves this app and comes back. */}
      <a className="button" href="/oauth2/authorization/atlas">
        Sign in to Atlas
      </a>
    </main>
  )
}

export function useBooks() {
  const subject = useSubject()
  return useQuery({ queryKey: keys.books(subject), queryFn: ({ signal }) => api.books(signal), refetchInterval: WATCH_MS })
}

function Shell() {
  const subject = useSubject()
  const client = useQueryClient()
  const signOut = useMutation({ mutationFn: api.signOut, onSuccess: () => endSession(client) })
  return (
    <>
      <a className="skip" href="#main">
        Skip to content
      </a>
      <header>
        <Link to="/books" className="brand">
          Atlas
        </Link>
        <BookSelector />
        <span className="who">Signed in as {subject}</span>
        <button type="button" onClick={() => signOut.mutate()} disabled={signOut.isPending}>
          Sign out
        </button>
      </header>
      <main id="main">
        {signOut.isError && <Failure error={signOut.error} />}
        <Outlet />
      </main>
    </>
  )
}

function BookSelector() {
  const { bookId } = useParams()
  const books = useBooks()
  const navigate = useNavigate()
  const items = books.data?.items ?? []
  if (!bookId || !items.some((b) => b.id === bookId)) return null
  return (
    <label>
      Book{' '}
      <select value={bookId} onChange={(e) => void navigate(`/books/${e.target.value}/runs`)}>
        {items.map((b) => (
          <option key={b.id} value={b.id}>
            {b.name} ({b.organisation})
          </option>
        ))}
      </select>
    </label>
  )
}

function BookLayout() {
  const { bookId } = useParams()
  const onPublished = useMatch('/books/:bookId/published')
  const books = useBooks()
  const failure = books.isError && <Failure error={books.error} onRetry={() => void books.refetch()} />
  if (!books.data) return failure || <Loading what="the book" />
  const book = books.data.items.find((b) => b.id === bookId)
  if (!book) return <NotFound what="book" />
  const publishedOnly = book.roles.every((r) => r === 'PORTFOLIO_MANAGER')
  if (publishedOnly && !onPublished) return <Navigate to={`/books/${book.id}/published`} replace />
  return (
    // The key discards selected files and messages when the book changes.
    <div key={book.id}>
      {/* The page stays, so nothing typed or chosen is lost. */}
      {failure}
      <nav aria-label={book.name}>
        {!publishedOnly && (
          <>
            <NavLink to="runs" end>
              Review queue
            </NavLink>
            <NavLink to="history">Compare revisions</NavLink>
            <NavLink to="rates">Exchange rates</NavLink>
          </>
        )}
        <NavLink to="published">Published reports</NavLink>
        {book.roles.includes('OPERATIONS') && (
          <>
            <NavLink to="data">Session files</NavLink>
            <NavLink to="imports">Import</NavLink>
            <NavLink to="mappings">Mappings</NavLink>
            <NavLink to="instruments">Instruments</NavLink>
          </>
        )}
      </nav>
      <Outlet context={book} />
    </div>
  )
}

export const useBook = () => useOutletContext<Book>()

function NotFound({ what }: { what: string }) {
  return (
    <>
      <PageTitle>Not found</PageTitle>
      <p>There is no such {what}, or you do not have access to it.</p>
      <Link to="/books">Choose a book</Link>
    </>
  )
}
