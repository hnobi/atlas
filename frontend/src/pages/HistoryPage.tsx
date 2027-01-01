import { useQuery } from '@tanstack/react-query'
import { Link, useSearchParams } from 'react-router'
import { api, type Changes, type Figure, type Run } from '../api/client'
import { useBook } from '../App'
import { digits, runState, utc, words } from '../format'
import { keys, useSubject } from '../session'
import { Answer, Fact, PageTitle, TableBox } from '../ui'
import { TimingFacts } from './Timing'
import { Sources } from './Trace'

/** The session is named by any of its runs. Without a choice, the newest is compared with the one before. */
export function HistoryPage() {
  const book = useBook()
  const scope = keys.book(useSubject(), book.id)
  const [params, setParams] = useSearchParams()
  const sessions = useQuery({
    queryKey: [...scope, 'sessions'],
    queryFn: ({ signal }) => api.sessions(book.id, signal),
  })
  const sessionRun = params.get('session') ?? sessions.data?.items[0]?.id ?? ''
  const revisions = useQuery({
    queryKey: [...scope, 'revisions', sessionRun],
    queryFn: ({ signal }) => api.revisions(book.id, sessionRun, signal),
    enabled: sessionRun !== '',
  })
  const runs = [...(revisions.data?.items ?? [])].sort((a, b) => a.revision - b.revision)
  const pick = (name: string, fallback?: Run) => runs.find((r) => r.id === params.get(name)) ?? fallback
  const before = pick('before', runs.at(-2))
  const after = pick('after', runs.at(-1))
  const choose = (name: string, value: string) => {
    const next = new URLSearchParams(params)
    next.set(name, value)
    setParams(next, { replace: true })
  }
  const changes = useQuery({
    queryKey: [...scope, 'changes', before?.id, after?.id],
    queryFn: ({ signal }) => api.changes(book.id, before?.id ?? '', after?.id ?? '', signal),
    enabled: before !== undefined && after !== undefined && before !== after,
  })
  const select = (name: string, label: string, value?: Run) => (
    <label>
      {label}
      <select value={value?.id ?? ''} onChange={(e) => choose(name, e.target.value)}>
        {runs.map((r) => (
          <option key={r.id} value={r.id}>
            Revision {r.revision}, {runState(r).text.toLowerCase()}, {utc(r.recordedAt)}
          </option>
        ))}
      </select>
    </label>
  )
  return (
    <>
      <PageTitle>Compare revisions</PageTitle>
      <Answer query={sessions} what="sessions">
        {(list) =>
          list.items.length === 0 ? (
            <p>Nothing has been calculated for this book yet.</p>
          ) : (
            <form className="filters" aria-label="Choose revisions" onSubmit={(e) => e.preventDefault()}>
              <label>
                Closing session
                <select
                  value={list.items.find((r) => r.closingDate === runs[0]?.closingDate)?.id ?? ''}
                  onChange={(e) => setParams({ session: e.target.value }, { replace: true })}
                >
                  {runs[0] && !list.items.some((r) => r.closingDate === runs[0]?.closingDate) && (
                    <option value="">{runs[0].closingDate}</option>
                  )}
                  {list.items.map((r) => (
                    <option key={r.id} value={r.id}>
                      {r.closingDate}
                    </option>
                  ))}
                </select>
              </label>
              {runs.length > 1 && (
                <>
                  {select('before', 'From', before)}
                  {select('after', 'To', after)}
                </>
              )}
            </form>
          )
        }
      </Answer>
      {sessionRun && (
        <Answer query={revisions} what="revisions">
          {() =>
            runs.length < 2 ? (
              <p>This session has one revision, so there is nothing to compare.</p>
            ) : before === after ? (
              <p>Choose two different revisions.</p>
            ) : (
              <Answer query={changes} what="the comparison">
                {(c) => <Comparison changes={c} />}
              </Answer>
            )
          }
        </Answer>
      )}
    </>
  )
}

const first = (run: Run) => (run.review === 'PUBLISHED' ? 'As originally published' : 'As calculated first')

function Comparison({ changes: c }: { changes: Changes }) {
  const older = c.before.revision < c.after.revision
  return (
    <>
      <div className="pair">
        <Side title={older ? first(c.before) : 'As calculated later'} run={c.before} by={c.beforeImport} />
        <Side title={older ? 'Recalculated with corrected inputs' : first(c.after)} run={c.after} by={c.afterImport} />
      </div>

      <section aria-labelledby="inputs">
        <h2 id="inputs">Changed source rows</h2>
        {c.inputs.length === 0 ? (
          <p>No source row differs.</p>
        ) : (
          <TableBox label="Changed cells">
            <table>
              <thead>
                <tr>
                  <th scope="col">Where</th>
                  <th scope="col">Column</th>
                  <th scope="col">Old value</th>
                  <th scope="col">New value</th>
                  <th scope="col">Old source</th>
                  <th scope="col">New source</th>
                </tr>
              </thead>
              <tbody>
                {c.inputs.map((x) => (
                  <tr key={`${x.role} ${x.session} ${x.key} ${x.column}`}>
                    <th scope="row">
                      {words(x.role)} {x.session}, {x.key}
                    </th>
                    <td>{x.column}</td>
                    <td>{x.before ?? 'No row'}</td>
                    <td>{x.after ?? 'No row'}</td>
                    <td>
                      <Sources sources={[x.beforeSource]} runId={c.before.id} />
                    </td>
                    <td>
                      <Sources sources={[x.afterSource]} runId={c.after.id} />
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </TableBox>
        )}
      </section>
      <section aria-labelledby="policy">
        <h2 id="policy">Policy</h2>
        {c.policy.length === 0 ? <p>The policy and calendar are the same.</p> : <Figures label="Changed policy" of={c.policy} />}
      </section>
      <section aria-labelledby="outputs">
        <h2 id="outputs">Results</h2>
        <Figures label="Reported results" of={c.outputs} />
      </section>
    </>
  )
}

function Side({ title, run, by }: { title: string; run: Run; by: Changes['beforeImport'] }) {
  const bookId = useBook().id
  return (
    <section aria-label={`${title}, revision ${run.revision}`}>
      <h2>{title}</h2>
      <dl>
        <Fact name="Revision">
          <Link to={`/books/${bookId}/runs/${run.id}`}>
            {run.revision}
          </Link>
          , recorded {utc(run.recordedAt)}
        </Fact>
        <Fact name="Session">
          {run.openingDate} to {run.closingDate}
        </Fact>
        <TimingFacts timing={run.timing} />
        <Fact name="Calculation method">{run.method}</Fact>
        <Fact name="Files imported by">{by?.importedBy ?? run.submittedBy}</Fact>
        <Fact name="Reason given">{by?.reason ?? 'None'}</Fact>
      </dl>
    </section>
  )
}

const label = (name: string) =>
  words(name)
    .replace(/ gbp$/i, ' in GBP')
    .replace(/ weight pct$/i, ' share in %')
    .replace(/^(Pnl)/, 'P&L')

const shown = (value?: string) =>
  value === undefined ? 'None' : /^[A-Z][A-Z_]+$/.test(value) ? words(value) : digits(value)

function Figures({ label: name, of }: { label: string; of: Figure[] }) {
  const measured = of.some((f) => f.difference !== undefined)
  return (
    <TableBox label={name}>
      <table>
        <thead>
          <tr>
            <th scope="col">Figure</th>
            <th scope="col" className="number">Old value</th>
            <th scope="col" className="number">New value</th>
            {measured && <th scope="col" className="number">Difference as reported</th>}
          </tr>
        </thead>
        <tbody>
          {of.map((f) => (
            <tr key={f.name} className={f.before === f.after ? undefined : 'selected'}>
              <th scope="row">{label(f.name)}</th>
              <td className="number">{shown(f.before)}</td>
              <td className="number">{shown(f.after)}</td>
              {measured && <td className="number">{f.difference === undefined ? '–' : digits(f.difference)}</td>}
            </tr>
          ))}
        </tbody>
      </table>
    </TableBox>
  )
}
