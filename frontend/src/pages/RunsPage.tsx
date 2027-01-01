import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect, useRef, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { api, ApiError, type Import, type Incident, type InstrumentIncident, type RateIncident, type Run, type RunFilter } from '../api/client'
import { useBook } from '../App'
import { pollDelay, reviewState, riskState, runState, utc } from '../format'
import { keys, useSubject, WATCH_MS } from '../session'
import { Badge, Failure, Loading, PageTitle, TableBox } from '../ui'

const STATUSES: Record<string, { label: string; filter: Partial<RunFilter> }> = {
  blocked: { label: 'Blocked', filter: { data: 'BLOCKED' } },
  invalid: { label: 'Invalid inputs', filter: { data: 'INVALID' } },
  failed: { label: 'Calculation failed', filter: { job: 'FAILED' } },
  ready: { label: 'Ready for review', filter: { data: 'READY_FOR_REVIEW' } },
  submitted: { label: 'Waiting for a reviewer', filter: { review: 'SUBMITTED' } },
  rejected: { label: 'Rejected', filter: { review: 'REJECTED' } },
  approved: { label: 'Approved, not published', filter: { review: 'APPROVED' } },
  queued: { label: 'Waiting to calculate', filter: { job: 'QUEUED' } },
  running: { label: 'Calculating', filter: { job: 'RUNNING' } },
}
const DATE = /^\d{4}-\d{2}-\d{2}$/

export function filterFrom(params: URLSearchParams): RunFilter {
  const date = (name: string) => {
    const value = params.get(name)
    return value && DATE.test(value) && !Number.isNaN(Date.parse(value)) ? value : undefined
  }
  const status = params.get('status') ?? ''
  return {
    ...(Object.hasOwn(STATUSES, status) ? STATUSES[status]?.filter : {}),
    risk: params.get('breach') === '1' ? 'BREACH' : undefined,
    from: date('from'),
    to: date('to'),
    submittedBy: params.get('by') || undefined,
    current: params.get('superseded') !== '1',
  }
}

/** What a calculation needs to know about the files it uses. */
type Calculable = Pick<Import, 'openingDate' | 'closingDate' | 'knowledgeCutoff'> & { manifestId: string }

export function RunsPage() {
  const book = useBook()
  const subject = useSubject()
  const client = useQueryClient()
  const [params] = useSearchParams()
  const filter = filterFrom(params)
  const scope = keys.book(subject, book.id)

  const waiting = useQuery({
    queryKey: [...scope, 'waiting'],
    queryFn: ({ signal }) => api.waiting(book.id, signal),
    refetchInterval: WATCH_MS,
  })
  const runs = useInfiniteQuery({
    queryKey: [...scope, 'runs', filter],
    queryFn: ({ pageParam, signal }) => api.runs(book.id, filter, pageParam, signal),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor,
    refetchInterval: (q) => pollDelay(q.state.data?.pages.flatMap((p) => p.items) ?? [], Date.now()) || WATCH_MS,
  })
  const rows = runs.data?.pages.flatMap((p) => p.items) ?? []

  // One key per distinct request, so repeating it after silence cannot calculate twice.
  const requestKeys = useRef(new Map<string, string>())
  const calculate = useMutation({
    mutationFn: (c: Calculable) => {
      const body = {
        manifestId: c.manifestId,
        openingDate: c.openingDate,
        closingDate: c.closingDate,
        knowledgeCutoff: c.knowledgeCutoff,
        bookRevision: book.revision,
      }
      const text = JSON.stringify(body)
      const key = requestKeys.current.get(text) ?? crypto.randomUUID()
      requestKeys.current.set(text, key)
      return api.submit(book.id, key, body)
    },
    onSettled: (_data, error) => {
      // After silence, keep the revision this page knows: a retry must repeat the same request.
      if (!(error instanceof ApiError && error.status === 0)) {
        void client.invalidateQueries({ queryKey: keys.books(subject) })
      }
      // A list still loading for the first time was asked for before this request, and would otherwise be kept.
      void client.cancelQueries({ queryKey: scope }).then(() => client.invalidateQueries({ queryKey: scope }))
    },
  })

  // A finished calculation can change what the book list and the missing sessions say.
  const pending = rows.filter((r) => r.job === 'QUEUED' || r.job === 'RUNNING').length
  const before = useRef(pending)
  useEffect(() => {
    if (pending < before.current) {
      void client.invalidateQueries({ queryKey: keys.books(subject) })
      void client.invalidateQueries({ queryKey: [...scope, 'waiting'] })
    }
    before.current = pending
  })

  // A late session is an incident already, so it is not listed a second time.
  const overdue = waiting.data?.incidents.filter((i) => i.kind === 'MISSING_INPUT').map((i) => i.session) ?? []
  const gaps = waiting.data?.missingSessions.filter((s) => !overdue.includes(s)) ?? []
  const canRun = book.roles.includes('ANALYST')
  const stale = calculate.error instanceof ApiError && calculate.error.code === 'BOOK_REVISION_STALE'
  return (
    <>
      <PageTitle>Review queue</PageTitle>
      <div role="status">
        {calculate.isSuccess && <p>Calculation requested for the session closing {calculate.variables.closingDate}.</p>}
      </div>
      {stale ? (
        <p role="alert">Someone else changed this book first. The list is up to date now, so look again and retry.</p>
      ) : (
        calculate.isError && (
          <Failure
            error={calculate.error}
            onRetry={
              calculate.error instanceof ApiError && calculate.error.status === 0
                ? () => calculate.mutate(calculate.variables)
                : undefined
            }
            safe="It may still have started. Trying again is safe: the same request is never calculated twice."
          />
        )
      )}

      {waiting.data && waiting.data.incidents.length + waiting.data.rateIncidents.length + waiting.data.instrumentIncidents.length > 0 && (
        <Incidents incidents={waiting.data.incidents} rates={waiting.data.rateIncidents} unknown={waiting.data.instrumentIncidents} />
      )}

      <section aria-labelledby="waiting">
        <h2 id="waiting">Not calculated yet</h2>
        {waiting.isError ? (
          <Failure error={waiting.error} onRetry={() => void waiting.refetch()} />
        ) : !waiting.data ? (
          <Loading what="waiting imports" />
        ) : (
          <>
            {gaps.map((s) => (
              <p key={s} className="missing">
                <Badge text="Missing" tone="bad" /> Nothing has been imported for the session closing {s}, but a later
                one opens from it.
              </p>
            ))}
            {waiting.data.imports.length > 0 && (
              <Waiting imports={waiting.data.imports} canRun={canRun} busy={calculate.isPending}
                onCalculate={calculate.mutate} />
            )}
            {gaps.length + waiting.data.imports.length === 0 && (
              <p>
                {overdue.length > 0
                  ? 'No imports are waiting.'
                  : 'No imports are waiting, and no session is missing between those imported.'}
              </p>
            )}
          </>
        )}
      </section>

      <section aria-labelledby="runs">
        <h2 id="runs">Runs</h2>
        <Filters />
        {runs.isError && rows.length === 0 ? (
          <Failure error={runs.error} onRetry={() => void runs.refetch()} />
        ) : !runs.data ? (
          <Loading what="runs" />
        ) : rows.length === 0 ? (
          <p>No runs match these filters.</p>
        ) : (
          <>
            {runs.isError && <Failure error={runs.error} onRetry={() => void runs.refetch()} />}
            <TableBox label="List of runs">
              <table>
                <caption>Runs that need someone come first, then the newest session.</caption>
                <thead>
                  <tr>
                    <th scope="col">Closing session</th>
                    <th scope="col">Opened from</th>
                    <th scope="col">Data</th>
                    <th scope="col">Risk</th>
                    <th scope="col">Review</th>
                    <th scope="col">Revision</th>
                    <th scope="col">Calculated by</th>
                    <th scope="col">Requested</th>
                    {canRun && <th scope="col">Action</th>}
                  </tr>
                </thead>
                <tbody>
                  {rows.map((r) => (
                    <RunLine key={r.id} run={r} canRun={canRun} busy={calculate.isPending}
                      onCalculate={calculate.mutate} />
                  ))}
                </tbody>
              </table>
            </TableBox>
            {runs.hasNextPage && (
              <button type="button" onClick={() => void runs.fetchNextPage()} disabled={runs.isFetchingNextPage}>
                Show more runs
              </button>
            )}
          </>
        )}
      </section>
    </>
  )
}

const INCIDENTS: Record<Incident['kind'], (i: Incident) => { title: string; next: string }> = {
  MISSING_INPUT: (i) => ({
    title: `The files for the session closing ${i.session} are late`,
    next: 'Get them from the source. Later sessions wait for them.',
  }),
  REFUSED_INPUT: (i) => ({
    title: `The set in the inbox folder “${i.subject}” was refused`,
    next: 'Import it by hand to see each error, then replace or remove the folder.',
  }),
  INBOX_UNAVAILABLE: () => ({ title: 'The inbox cannot be read', next: 'Nothing is imported until it can.' }),
  CALENDAR_ENDING: (i) => ({
    title: `The calendar ends on ${i.session}`,
    next: 'Supply a longer one. After that date Atlas cannot tell that a session is missing.',
  }),
  CALCULATION_LATE: (i) => ({
    title: `The session closing ${i.session} has waited over 15 minutes to be calculated`,
    next: 'Check that the server is running.',
  }),
  CALCULATION_FAILED: (i) => ({ title: `Calculating the session closing ${i.session} failed`, next: 'Check the server log.' }),
  RUN_BLOCKED: (i) => ({ title: `The session closing ${i.session} is blocked`, next: 'Resolve its exceptions.' }),
  RUN_INVALID: (i) => ({ title: `The inputs of the session closing ${i.session} are invalid`, next: 'Correct the source files.' }),
  IMPORT_REFUSED: (i) => ({
    title: `The scheduled import closing ${i.session} cannot be calculated`,
    next: 'Calculate it by hand to see why, then import its files again with the policy and calendar that apply.',
  }),
  RULES_REPLACED: (i) => ({
    title: `The policy or calendar of the session closing ${i.session} was replaced`,
    next: 'Import its files again with the ones that apply.',
  }),
  OPENING_SUPERSEDED: (i) => ({
    title: `The session closing ${i.session} opens from a close that has changed`,
    next: 'Calculate it again, then each later one. If its opening files are out of date too, import them again.',
  }),
  IMPORT_WAITING: (i) => ({
    title: `Nobody has calculated the import closing ${i.session}`,
    next: 'Calculate it below. The schedule only calculates what it imported itself.',
  }),
}

const RATES: Record<RateIncident['kind'], (i: RateIncident) => { title: string; next: string }> = {
  RATE_MISSING: (i) => ({
    title: `There is no exchange rate for ${i.session}`,
    next: 'The European Central Bank has not given one yet. Atlas keeps asking and fills nothing in.',
  }),
  RATE_REPLACED: (i) => ({
    title: `The session closing ${i.session} used an exchange rate that was changed`,
    next: 'Import its files again with the new rate.',
  }),
}

function Incidents({ incidents, rates, unknown }: { incidents: Incident[]; rates: RateIncident[]; unknown: InstrumentIncident[] }) {
  const all = [
    ...incidents.map((i) => ({ i, ...INCIDENTS[i.kind](i) })),
    ...rates.map((i) => ({ i, ...RATES[i.kind](i) })),
  ]
  return (
    <section aria-labelledby="incidents">
      <h2 id="incidents">Open incidents</h2>
      <ul className="incidents">
        {all.map(({ i, title, next }) => (
          <li key={i.id} className="notice bad">
            <strong>{i.runId ? <Link to={i.runId}>{title}</Link> : title}.</strong> {next}{' '}
            <span className="quiet">Since {utc(i.openedAt)}</span>
          </li>
        ))}
        {unknown.map((i) => (
          <li key={i.id} className="notice bad">
            <strong>Unknown instrument: {i.subject}.</strong> Operations has to say which instrument it is.{' '}
            <span className="quiet">Since {utc(i.openedAt)}</span>
          </li>
        ))}
      </ul>
    </section>
  )
}

interface CalculateProps {
  canRun: boolean
  busy: boolean
  onCalculate: (c: Calculable) => void
}

function Waiting({ imports, canRun, busy, onCalculate }: CalculateProps & { imports: Import[] }) {
  return (
    <TableBox label="Imports to calculate">
      <table>
        <thead>
          <tr>
            <th scope="col">Closing session</th>
            <th scope="col">Opens from</th>
            <th scope="col">Knowledge cutoff</th>
            <th scope="col">Imported by</th>
            <th scope="col">Imported</th>
            <th scope="col">Action</th>
          </tr>
        </thead>
        <tbody>
          {imports.map((i) => (
            <tr key={i.manifestId}>
              <th scope="row">
                {i.closingDate} {i.repeated && <Badge text="Replaces a correction" tone="warn" />}{' '}
                {i.sessionRemoved && <Badge text="No longer a session" tone="plain" />}
              </th>
              <td>{i.openingDate}</td>
              <td>{utc(i.knowledgeCutoff)}</td>
              <td>{i.importedBy}</td>
              <td>{utc(i.receivedAt)}</td>
              <td>
                {i.sessionRemoved ? (
                  'Nothing to do'
                ) : canRun ? (
                  <button type="button" disabled={busy} onClick={() => onCalculate(i)}>
                    Calculate<span className="hidden"> the session closing {i.closingDate}</span>
                  </button>
                ) : (
                  'Needs an analyst'
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </TableBox>
  )
}

function RunLine({ run, canRun, busy, onCalculate }: CalculateProps & { run: Run }) {
  const manifestId = run.manifestId
  const outdated = run.openingSuperseded && !run.supersededBy
  return (
    <tr>
      <th scope="row">
        <Link to={run.id}>
          {run.closingDate}
          <span className="hidden"> revision {run.revision}</span>
        </Link>
      </th>
      <td>
        {run.openingDate}{' '}
        {outdated && <Badge text="Corrected since" tone="bad" />}
        {run.openingRejected && <Badge text="Rejected" tone="bad" />}
      </td>
      <td className="badges">
        <Badge {...runState(run)} />
        {run.sessionRemoved && <Badge text="No longer a session" tone="plain" />}
        {run.rulesReplaced && <Badge text="Rules replaced" tone="bad" />}
        {run.rateReplaced && <Badge text="Rate changed" tone="bad" />}
        {run.supersededBy && <Badge text="Superseded" tone="plain" />}
      </td>
      <td>
        <Badge {...riskState(run)} />
      </td>
      <td>{run.data === 'READY_FOR_REVIEW' ? <Badge {...reviewState(run)} /> : '–'}</td>
      <td className="number">{run.revision}</td>
      <td>{run.submittedBy}</td>
      <td>{utc(run.recordedAt)}</td>
      {canRun && (
        <td>
          {outdated && manifestId && !run.rulesReplaced && !run.sessionRemoved ? (
            <button type="button" disabled={busy} onClick={() => onCalculate({ ...run, manifestId })}>
              Recalculate<span className="hidden"> the session closing {run.closingDate}</span>
            </button>
          ) : (
            '–'
          )}
        </td>
      )}
    </tr>
  )
}

/** Filters live in the URL, so a view can be bookmarked and the back button works. */
function Filters() {
  const [params, setParams] = useSearchParams()
  const by = params.get('by') ?? ''
  const [typed, setTyped] = useState(by)
  useEffect(() => setTyped(by), [by])
  const set = (name: string, value: string) => {
    if (value === (params.get(name) ?? '')) return
    const next = new URLSearchParams(params)
    if (value) next.set(name, value)
    else next.delete(name)
    setParams(next)
  }
  const check = (name: string) => ({
    type: 'checkbox',
    checked: params.get(name) === '1',
    onChange: (e: { target: HTMLInputElement }) => set(name, e.target.checked ? '1' : ''),
  })
  return (
    <form
      className="filters"
      aria-label="Filter runs"
      onSubmit={(e) => {
        e.preventDefault()
        set('by', typed.trim())
      }}
    >
      <label>
        Status
        <select value={params.get('status') ?? ''} onChange={(e) => set('status', e.target.value)}>
          <option value="">Any</option>
          {Object.entries(STATUSES).map(([value, s]) => (
            <option key={value} value={value}>
              {s.label}
            </option>
          ))}
        </select>
      </label>
      <label>
        Closing from
        <input type="date" value={params.get('from') ?? ''} onChange={(e) => set('from', e.target.value)} />
      </label>
      <label>
        Closing to
        <input type="date" value={params.get('to') ?? ''} onChange={(e) => set('to', e.target.value)} />
      </label>
      <label>
        Calculated by
        <input value={typed} onChange={(e) => setTyped(e.target.value)} onBlur={() => set('by', typed.trim())} />
      </label>
      <label className="check">
        <input {...check('breach')} />
        Limit breaches only
      </label>
      <label className="check">
        <input {...check('superseded')} />
        Include superseded
      </label>
    </form>
  )
}
