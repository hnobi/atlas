import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect, useRef, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { api, ApiError, type Cash, type Exception, type Investigation } from '../api/client'
import { describe, utc } from '../format'
import { useRequestKey } from '../requestKey'
import { Answer, Badge, Failure, Loading, PageTitle, TableBox } from '../ui'
import { useRun } from './RunLayout'
import { CashTrace, InstrumentTrace } from './Trace'
import { More, usePages } from './usePages'

export function BreaksPage() {
  const { run } = useRun()
  const [params, setParams] = useSearchParams()
  const selected = run.exceptions.find((e) => e.id === params.get('exception'))
  return (
    <>
      <PageTitle>Exceptions</PageTitle>
      {run.exceptions.length === 0 ? (
        <p>Units and cash agree with the statement, and nothing is above its limit.</p>
      ) : (
        <TableBox label="List of exceptions">
          <table>
            <caption>Select one to see the evidence and who is working on it.</caption>
            <thead>
              <tr>
                <th scope="col">What is wrong</th>
                <th scope="col" className="number">Expected</th>
                <th scope="col" className="number">Observed</th>
                <th scope="col" className="number">Difference</th>
                <th scope="col">Owner</th>
                <th scope="col">Effect</th>
              </tr>
            </thead>
            <tbody>
              {run.exceptions.map((e) => {
                const d = describe(e)
                return (
                  <tr key={e.id} className={e === selected ? 'selected' : undefined}>
                    <th scope="row">
                      <button
                        type="button"
                        className="plain-button"
                        aria-expanded={e === selected}
                        onClick={() => setParams(e === selected ? {} : { exception: e.id }, { replace: true })}
                      >
                        {d.title}
                      </button>
                    </th>
                    <td className="number">{d.expected ?? '–'}</td>
                    <td className="number">{d.observed ?? '–'}</td>
                    <td className="number">{d.difference ?? '–'}</td>
                    <td>{e.assignee ?? 'Nobody'}</td>
                    <td>
                      {e.kind === 'WEIGHT' ? (
                        <Badge text="Limit breach" tone="warn" />
                      ) : (
                        <Badge text="Blocks review" tone="bad" />
                      )}
                    </td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </TableBox>
      )}
      {selected && <Details key={selected.id} exception={selected} />}
    </>
  )
}

function Details({ exception }: { exception: Exception }) {
  const { book, run, scope } = useRun()
  const heading = useRef<HTMLHeadingElement>(null)
  useEffect(() => heading.current?.focus(), [])
  const investigation = useQuery({
    queryKey: [...scope, 'exception', exception.id],
    queryFn: ({ signal }) => api.investigation(book.id, run.id, exception.id, signal),
  })
  const canImport = book.roles.includes('OPERATIONS')
  return (
    <section aria-labelledby="exception">
      <h2 id="exception" ref={heading} tabIndex={-1}>
        {describe(exception).title}
      </h2>
      <h3>Evidence</h3>
      <Evidence exception={exception} />
      {exception.kind !== 'WEIGHT' && !run.supersededBy && (
        <p>
          Nothing here can be edited. If a source file is wrong, import the corrected set and calculate it. This run
          stays as it is and will link to the new one.{' '}
          {canImport ? <Link to={`/books/${book.id}/imports`}>Import a corrected set</Link> : 'Importing needs the Operations role.'}
        </p>
      )}
      <h3>Who is working on it</h3>
      <Answer query={investigation} what="comments">
        {(data) => <People data={data} />}
      </Answer>
    </section>
  )
}

function Evidence({ exception: e }: { exception: Exception }) {
  const { book, run, scope } = useRun()
  const instrumentId = e.kind === 'CASH' ? undefined : e.instrumentId
  const cash = useQuery({
    queryKey: [...scope, 'cash'],
    queryFn: ({ signal }) => api.cash(book.id, run.id, signal),
    enabled: e.kind === 'CASH',
    staleTime: Infinity,
  })
  const trace = useQuery({
    queryKey: [...scope, 'instrument', instrumentId],
    queryFn: ({ signal }) => api.instrument(book.id, run.id, instrumentId ?? '', signal),
    enabled: instrumentId !== undefined,
    staleTime: Infinity,
  })
  return (
    <>
      {e.kind === 'CASH' && (
        <Answer query={cash} what="the cash entries">
          {(c) => <CashEntries cash={c} />}
        </Answer>
      )}
      {instrumentId !== undefined && (
        <Answer query={trace} what={instrumentId}>
          {(t) => <InstrumentTrace trace={t} />}
        </Answer>
      )}
      {(e.kind === 'OPENING' || e.kind === 'PREVIOUS_CLOSE') && run.openedFrom && (
        <p>
          <Link to={`/books/${book.id}/runs/${run.openedFrom}`}>Open the previous close</Link>
        </p>
      )}
      {(e.kind === 'VALUATION' || e.kind === 'RESIDUAL') && (
        <p>
          {e.kind === 'VALUATION' && 'The external file gives totals only, so the gap cannot be split by instrument. '}
          <Link to={`/books/${book.id}/runs/${run.id}`}>See how Atlas reached its figures</Link>
        </p>
      )}
    </>
  )
}

function CashEntries({ cash }: { cash: Cash }) {
  const { book, run, scope } = useRun()
  const { rows, more } = usePages([...scope, 'cash steps'], (cursor, signal) =>
    api.cashSteps(book.id, run.id, cursor, signal),
  )
  return (
    <>
      {rows ? (
        <CashTrace cash={cash} steps={rows} unfinished={more.exists} />
      ) : (
        !more.error && <Loading what="the cash entries" />
      )}
      <More more={more} what="entries" />
    </>
  )
}

function People({ data }: { data: Investigation }) {
  const { book } = useRun()
  return (
    <>
      <p>
        Owner: <strong>{data.assignee ?? 'Nobody'}</strong>
      </p>
      {data.notes.length === 0 ? (
        <p>Nobody has commented yet.</p>
      ) : (
        <ol className="notes" aria-label="History of this exception">
          {data.notes.map((n) => (
            <li key={n.id}>
              <span className="quiet">
                {n.actor}, {utc(n.recordedAt)}
              </span>
              <br />
              {n.kind === 'COMMENT' ? (
                <span className="prose">{n.text}</span>
              ) : n.assignee ? (
                `Assigned it to ${n.assignee}`
              ) : (
                'Handed it back'
              )}
            </li>
          ))}
        </ol>
      )}
      {book.roles.includes('ANALYST') ? <Actions data={data} /> : <p>Commenting and assigning need the Analyst role.</p>}
    </>
  )
}

function Actions({ data }: { data: Investigation }) {
  const { book, run, scope } = useRun()
  const client = useQueryClient()
  const id = data.exception.id
  const [text, setText] = useState('')
  const [assignee, setAssignee] = useState(data.assignee ?? '')
  const refresh = () => client.invalidateQueries({ queryKey: scope })
  const commentKey = useRequestKey()
  const assignKey = useRequestKey()
  const comment = useMutation({
    mutationFn: (said: string) => api.comment(book.id, run.id, id, commentKey.of(said), said),
    onSuccess: () => {
      commentKey.done()
      setText('')
      return refresh()
    },
  })
  const assign = useMutation({
    mutationFn: ({ to, version }: { to: string; version: string }) =>
      api.assign(book.id, run.id, id, assignKey.of(`${to} ${version}`), version, to || undefined),
    onSuccess: refresh,
    onError: (e) => {
      if (e instanceof ApiError && e.status === 412) void refresh()
    },
  })
  const stale = assign.error instanceof ApiError && assign.error.status === 412
  return (
    <>
      <form
        className="filters"
        aria-label="Assign"
        onSubmit={(e) => {
          e.preventDefault()
          assign.mutate({ to: assignee, version: data.version })
        }}
      >
        <label>
          Assign to
          <select value={assignee} onChange={(e) => setAssignee(e.target.value)}>
            <option value="">Nobody</option>
            {data.assignees.map((a) => (
              <option key={a}>{a}</option>
            ))}
          </select>
        </label>
        <button type="submit" disabled={assign.isPending || assignee === (data.assignee ?? '')}>
          Assign
        </button>
      </form>
      {stale ? (
        <p role="alert">Someone added to this exception first. The history above is up to date now, so look again.</p>
      ) : (
        assign.isError && <Failure error={assign.error} safe="It may still have been saved. Assign again is safe." />
      )}
      <form
        aria-label="Comment"
        onSubmit={(e) => {
          e.preventDefault()
          comment.mutate(text)
        }}
      >
        <label className="field">
          Comment
          <textarea rows={3} maxLength={4000} value={text} onChange={(e) => setText(e.target.value)} />
        </label>
        <button type="submit" disabled={comment.isPending || !text.trim()}>
          Add comment
        </button>
      </form>
      {comment.isError && (
        <Failure error={comment.error} safe="It may still have been saved. Adding the same text again is safe." />
      )}
      <div role="status">
        {comment.isSuccess && <p>Comment added.</p>}
        {assign.isSuccess && <p>Owner changed.</p>}
      </div>
    </>
  )
}
