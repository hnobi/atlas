import { useInfiniteQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { api, type Publication } from '../api/client'
import { useBook } from '../App'
import { riskState, utc } from '../format'
import { keys, useSubject } from '../session'
import { Badge, Failure, Loading, PageTitle, TableBox } from '../ui'

/** Every role on the book may read these. For a portfolio manager it is the only page of the book. */
export function PublishedPage() {
  const book = useBook()
  const subject = useSubject()
  const list = useInfiniteQuery({
    queryKey: [...keys.book(subject, book.id), 'published'],
    queryFn: ({ pageParam, signal }) => api.publications(book.id, pageParam, signal),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor,
  })
  const items = list.data?.pages.flatMap((p) => p.items) ?? []
  const canOpenRuns = book.roles.some((r) => r !== 'PORTFOLIO_MANAGER')
  return (
    <>
      <PageTitle>Published reports</PageTitle>
      {list.isError && <Failure error={list.error} onRetry={() => void list.refetch()} />}
      {!list.data ? (
        !list.isError && <Loading what="published reports" />
      ) : items.length === 0 ? (
        <p>Nothing has been published for this book yet.</p>
      ) : (
        <TableBox label="List of published reports">
          <table>
            <caption>Newest first. A published report never changes. A correction is published as another one.</caption>
            <thead>
              <tr>
                <th scope="col">Closing session</th>
                <th scope="col">Report</th>
                <th scope="col">Status</th>
                <th scope="col">Risk</th>
                <th scope="col">Approved by</th>
                <th scope="col">Published</th>
                <th scope="col">Report ID</th>
              </tr>
            </thead>
            <tbody>
              {items.map((p) => (
                <tr key={p.id} id={p.id}>
                  <th scope="row">
                    {canOpenRuns ? <Link to={`/books/${book.id}/runs/${p.runId}/review`}>{p.closingDate}</Link> : p.closingDate}
                    , revision {p.revision}
                  </th>
                  <td>
                    <ReportLinks bookId={book.id} publication={p} />
                  </td>
                  <td>
                    <Status publication={p} />
                  </td>
                  <td>
                    <Badge {...riskState(p)} />
                  </td>
                  <td>{p.approvedBy}</td>
                  <td>
                    {utc(p.publishedAt)} by {p.publishedBy}
                  </td>
                  <td>
                    <code>{p.id}</code>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </TableBox>
      )}
      {list.hasNextPage && (
        <button type="button" onClick={() => void list.fetchNextPage()} disabled={list.isFetchingNextPage}>
          Show more reports
        </button>
      )}
    </>
  )
}

function Status({ publication: p }: { publication: Publication }) {
  if (p.sessionRemoved) {
    return (
      <>
        <Badge text="No longer a session" tone="warn" /> The calendar was corrected after this was published
      </>
    )
  }
  if (!p.superseded && (p.openingSuperseded || p.openingRejected || p.rulesReplaced)) {
    return (
      <>
        <Badge text="Out of date" tone="bad" />{' '}
        {p.openingSuperseded
          ? 'An earlier session was corrected or is being replaced, and this one opens from it'
          : p.openingRejected
            ? 'An earlier session was rejected, and this one opens from it'
            : 'Its policy or calendar was replaced after this was published'}
      </>
    )
  }
  if (!p.superseded) return <Badge text="Current" tone="good" />
  return (
    <>
      <Badge text="Superseded" tone="warn" />{' '}
      {/* A replacement is always published later, so it is further up this list. */}
      {p.replacementId ? <a href={`#${p.replacementId}`}>See the replacement</a> : 'The correction is not published yet'}
    </>
  )
}

/** Plain links: the browser shows and saves the server's own bytes. */
export function ReportLinks({ bookId, publication: p }: { bookId: string; publication: Publication }) {
  const base = `/v1/books/${bookId}/runs/${p.runId}/publications/${p.id}`
  const which = <span className="hidden"> for {p.closingDate}, revision {p.revision}</span>
  return (
    <>
      <a href={`${base}/report.html`} target="_blank" rel="noreferrer">
        Open to print{which}
      </a>
      {', '}
      <a href={`${base}/report.json`} download>
        Download JSON{which}
      </a>
    </>
  )
}
