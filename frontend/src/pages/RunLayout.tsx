import { useQuery } from '@tanstack/react-query'
import { Link, NavLink, Outlet, useOutletContext, useParams } from 'react-router'
import { api, type Book, type RunDetail } from '../api/client'
import { useBook } from '../App'
import { digits, money, pollDelay, reviewState, riskState, runState, toPercent, utc, words } from '../format'
import { keys, useSubject } from '../session'
import { Badge, Fact, Failure, Loading, PageTitle } from '../ui'
import { TimingFacts } from './Timing'

export interface RunContext {
  book: Book
  run: RunDetail
  scope: string[]
}
export const useRun = () => useOutletContext<RunContext>()

/** What every page of a run keeps in view: which run it is, and whether it can be relied on. */
export function RunLayout() {
  const { runId = '' } = useParams()
  return <Run key={runId} runId={runId} />
}

function Run({ runId }: { runId: string }) {
  const book = useBook()
  const scope = keys.run(useSubject(), book.id, runId)
  const run = useQuery({
    queryKey: [...scope, 'summary'],
    queryFn: ({ signal }) => api.run(book.id, runId, signal),
    refetchInterval: (q) => (q.state.data ? pollDelay([q.state.data], Date.now()) : false),
  })
  if (!run.data) {
    return run.isError ? (
      <>
        <PageTitle>Run</PageTitle>
        <Failure error={run.error} onRetry={() => void run.refetch()} />
      </>
    ) : (
      <Loading what={`run ${runId}`} />
    )
  }
  return (
    <>
      <Identity book={book} run={run.data} scope={scope} />
      <State book={book} run={run.data} />
      {run.data.closingValue === undefined ? (
        <NoFigures run={run.data} />
      ) : (
        <>
          <nav aria-label="This run" className="tabs">
            <NavLink to="." end>
              Value and P&amp;L
            </NavLink>
            <NavLink to="holdings">Holdings</NavLink>
            <NavLink to="breaks">Exceptions ({run.data.exceptions.length})</NavLink>
            <NavLink to="risk">Risk</NavLink>
            <NavLink to="review">Review</NavLink>
          </nav>
          <div className={run.data.data === 'BLOCKED' ? 'provisional' : undefined}>
            <Outlet context={{ book, run: run.data, scope } satisfies RunContext} />
          </div>
        </>
      )}
    </>
  )
}

function Identity({ book, run, scope }: RunContext) {
  // The same request the first page makes, so it is asked for once.
  const bridge = useQuery({
    queryKey: [...scope, 'bridge'],
    queryFn: ({ signal }) => api.bridge(book.id, run.id, signal),
    enabled: run.closingValue !== undefined,
    staleTime: Infinity,
  })
  return (
    <dl className="identity" aria-label="This run">
      <Fact name="Book">{book.name}</Fact>
      <Fact name="Session">
        {run.openingDate} to {run.closingDate}
      </Fact>
      <Fact name="Exchange time zone">{bridge.data?.timeZone ?? '–'}</Fact>
      <TimingFacts timing={run.timing} />
      <Fact name="Data">
        <Badge {...runState(run)} />
      </Fact>
      <Fact name="Risk">
        <Badge {...riskState(run)} />
      </Fact>
      <Fact name="Review">
        <Badge {...reviewState(run)} />
      </Fact>
      <Fact name="Revision">
        {run.revision}, calculated by {run.submittedBy}{' '}
        <Link to={`/books/${book.id}/history?session=${run.id}`}>Compare</Link>
      </Fact>
      <Fact name="Run ID">
        <code>{run.id}</code>
      </Fact>
    </dl>
  )
}

function State({ book, run }: { book: Book; run: RunDetail }) {
  const breaches = run.exceptions.filter((e) => e.kind === 'WEIGHT')
  return (
    <>
      {run.supersededBy && (
        <p className="notice">
          <strong>Superseded.</strong> A later revision replaced this run. This one is kept as it was.{' '}
          <Link to={`/books/${book.id}/runs/${run.supersededBy}`}>
            Open the replacement
          </Link>
        </p>
      )}
      {run.sessionRemoved && (
        <p className="notice">
          <strong>No longer a session.</strong> The registered calendar has none on {run.closingDate}, so this run needs
          nothing more{run.review === 'PUBLISHED' ? '. Its published report is marked.' : ' and cannot be published.'}
        </p>
      )}
      {run.rulesReplaced && (
        <p className="notice bad">
          <strong>Policy or calendar replaced.</strong> The rules registered for this session are not the ones this
          run used. Import its files again with the policy and calendar that apply.
        </p>
      )}
      {run.replacedRates.map((r) => (
        <p key={`${r.day} ${r.currency}`} className="notice bad">
          <strong>Exchange rate changed.</strong> This run used {r.used} {r.currency} for 1 EUR on {r.day}. The European
          Central Bank changed it to {r.now}, and Atlas noticed at {utc(r.changedAt)}. The figures here are as they were.
          Import the files again with the new rate to replace them.
        </p>
      ))}
      {run.openingSuperseded && (
        <p className="notice bad">
          <strong>Opens from an outdated close.</strong> An earlier session was corrected, needs importing again or is
          missing. Calculate the earlier ones first, then this one again from the review queue.
        </p>
      )}
      {run.openingRejected && (
        <p className="notice bad">
          <strong>Opens from a rejected session.</strong> A reviewer rejected an earlier session. That one, or a
          correction of it, has to be approved before this one can be submitted, approved or published.
        </p>
      )}
      {run.data === 'BLOCKED' && (
        <p className="notice bad">
          <strong>Provisional figures.</strong> A discrepancy is unresolved, so these figures cannot be reviewed or
          published.
        </p>
      )}
      {run.largeFlows.map((f) => (
        <p key={f.eventId} className="notice">
          <strong>Large flow.</strong> {f.eventId} moves {money(f.amountUsd, '$', true)}, which is {digits(f.openingPct)}%
          of the opening value. Check that it is money moved in or out and not a cost or a profit.{' '}
          <Link to={`/books/${book.id}/runs/${run.id}?driver=FLOWS`}>See its row</Link>
        </p>
      ))}
      <RateNotes of={run.currencies} />
      {breaches.map((e) => (
        <p key={e.id} className="notice warn">
          <strong>Limit breach.</strong> {e.instrumentId} is {e.actualPct}% of the book against a limit of{' '}
          {toPercent(e.limit ?? '')}%.{' '}
          {run.review === 'APPROVED' || run.review === 'PUBLISHED'
            ? 'A reviewer acknowledged it, which does not waive it.'
            : 'A reviewer must acknowledge it.'}{' '}
          <Link to="risk">See the exact excess</Link>
        </p>
      ))}
    </>
  )
}

/** Nothing here is a mistake. It is what a reviewer should know before trusting the currency effect. */
function RateNotes({ of }: { of: RunDetail['currencies'] }) {
  return (
    <>
      {of?.carriedRates.map((r) => (
        <p key={`${r.session} ${r.currency}`} className="notice">
          <strong>Older exchange rate.</strong> The session of {r.session} uses the {r.currency} rate of {r.fixedOn},{' '}
          {r.ageDays} {r.ageDays === 1 ? 'day' : 'days'} old, because nothing was fixed on {r.session}.
        </p>
      ))}
      {of?.lateRates.map((r) => (
        <p key={`${r.session} ${r.currency}`} className="notice">
          <strong>Late exchange rate.</strong> The {r.currency} rate for {r.session} was published {r.publishedAfter}.
        </p>
      ))}
      {of?.policyChanges.map((c) => (
        <p key={c.setting} className="notice">
          <strong>FX policy changed.</strong> {words(c.setting)} was {c.before} at the opening and is {c.after} at the
          close. Part of the currency effect can come from that, and the files cannot say how much.
        </p>
      ))}
    </>
  )
}

function NoFigures({ run }: { run: RunDetail }) {
  const text =
    run.job === 'FAILED'
      ? 'The calculation failed, so there are no figures. The inputs are kept.'
      : run.job !== 'SUCCEEDED'
        ? `Calculating the session closing ${run.closingDate}. Figures appear here when it is done.`
        : (run.reason ?? 'The inputs were invalid, so there are no figures.')
  return (
    <>
      <PageTitle>Value and P&amp;L</PageTitle>
      <p role="status">{text}</p>
      <dl className="stats">
        <Fact name="Opening value">–</Fact>
        <Fact name="Net flows">–</Fact>
        <Fact name="Economic P&L">–</Fact>
        <Fact name="Closing value">–</Fact>
      </dl>
      {run.job === 'SUCCEEDED' && <p>Correct the source files and import them again.</p>}
    </>
  )
}
