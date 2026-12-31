import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router'
import { api, ApiError, type Decision, type Publication, type Review } from '../api/client'
import { reviewState, toPercent, utc, words } from '../format'
import { useRequestKey } from '../requestKey'
import { keys, useSubject } from '../session'
import { Answer, Badge, Fact, Failure, PageTitle } from '../ui'
import { CheckFacts } from './Checks'
import { ReportLinks } from './PublishedPage'
import { useRun } from './RunLayout'

type Action = Decision['action']
interface Wanted {
  action: Action
  version: string
  acknowledged: string[]
  comment: string
}

const NEXT: Record<Review['review'], Action[]> = {
  DRAFT: ['SUBMIT'],
  SUBMITTED: ['APPROVE', 'REJECT'],
  REJECTED: ['SUBMIT'],
  APPROVED: ['PUBLISH'],
  PUBLISHED: [],
}
const BUTTON: Record<Action, string> = {
  SUBMIT: 'Submit for review', APPROVE: 'Approve', REJECT: 'Reject', PUBLISH: 'Publish the report',
}
const DONE: Record<Action, string> = {
  SUBMIT: 'Submitted for review.', APPROVE: 'Approved. It can be published now.', REJECT: 'Rejected.',
  PUBLISH: 'Published.',
}

export function ReviewPage() {
  const { book, run, scope } = useRun()
  const review = useQuery({
    queryKey: [...scope, 'reviews'],
    queryFn: ({ signal }) => api.reviews(book.id, run.id, signal),
  })
  return (
    <>
      <PageTitle>Review</PageTitle>
      <Answer query={review} what="the review">
        {(r) => (
          <>
            {r.laterPolicy && (
              <p className="notice warn">
                <strong>A later policy exists.</strong> {r.laterPolicy}. This run’s knowledge cutoff is earlier, so the
                policy was not applied.
              </p>
            )}
            {r.earlierRejection && !['APPROVED', 'PUBLISHED'].includes(r.review) && (
              <div className="notice warn">
                <p>
                  <strong>This session was rejected before.</strong> {r.earlierRejection.actor} rejected{' '}
                  <Link to={`/books/${book.id}/runs/${r.earlierRejection.runId}/review`}>
                    revision {r.earlierRejection.revision}
                  </Link>{' '}
                  on {utc(r.earlierRejection.decidedAt)}. Check that this revision puts it right.
                </p>
                <p className="prose">{r.earlierRejection.comment}</p>
              </div>
            )}
            {r.openingUnreviewed && !run.openingRejected && !run.openingSuperseded && r.review !== 'PUBLISHED' && (
              <p className="notice warn">
                <strong>The session before this one has not been approved.</strong> This one opens from its close. If it
                is rejected, this one has to wait.
              </p>
            )}
            <p>
              The source declares what was known at the cutoff.{' '}
              {run.timing.ingestionDelayText
                ? `Atlas received these files ${run.timing.ingestionDelayText.toLowerCase()}.`
                : 'Atlas has no record of when it received these files.'}{' '}
              The delay is for information. It does not show that the data was available by the cutoff.
            </p>
            {run.evidence && (
              <section aria-labelledby="evidence">
                <h2 id="evidence">What the checks rest on</h2>
                <dl>
                  <CheckFacts run={run} />
                </dl>
              </section>
            )}
            <Decide review={r} />
            {r.publication && <Receipt publication={r.publication} />}
            <History review={r} />
          </>
        )}
      </Answer>
    </>
  )
}

/** Acknowledgements belong to the version they were given for. A new version needs them again. */
function Decide({ review }: { review: Review }) {
  const { book, run, scope } = useRun()
  const subject = useSubject()
  const client = useQueryClient()
  const requestKey = useRequestKey()
  const breaches = run.exceptions.filter((e) => e.kind === 'WEIGHT')
  const [given, setGiven] = useState({ version: review.version, ids: [] as string[] })
  const [comment, setComment] = useState('')
  const [changed, setChanged] = useState(false)
  const seen = useRef(review.version)
  const mine = useRef('')
  const latest = review.publication?.id ?? review.events.at(-1)?.id

  // Our own decision also changes the version. Anything else that does must be looked at again.
  useEffect(() => {
    if (seen.current === review.version) return
    seen.current = review.version
    setChanged(latest !== mine.current)
  }, [review.version, latest])

  const send = useMutation({
    mutationFn: (w: Wanted): Promise<{ id: string }> => {
      const key = requestKey.of(JSON.stringify(w))
      if (w.action === 'PUBLISH') return api.publish(book.id, run.id, key, w.version)
      return api.decide(book.id, run.id, key, w.version, {
        action: w.action, acknowledgedBreachIds: w.acknowledged, comment: w.comment || undefined,
      })
    },
    onSuccess: ({ id }) => {
      requestKey.done()
      mine.current = id
      setChanged(false)
      setComment('')
      return refresh()
    },
    onError: (e) => {
      // After silence the same request can be repeated. After a refusal, show how things are now.
      if (!(e instanceof ApiError && e.status === 0)) void refresh()
    },
  })
  const refresh = () =>
    Promise.all([
      client.invalidateQueries({ queryKey: scope }),
      client.invalidateQueries({ queryKey: keys.books(subject) }),
    ])

  const ids = given.version === review.version ? given.ids : []
  const next = NEXT[review.review]
  const decisions = next.flatMap((action) => review.decisions.filter((d) => d.action === action))
  const canApprove = decisions.some((d) => d.action === 'APPROVE' && d.allowed)
  const mayDecide = decisions.some((d) => d.allowed)
  const stale = send.error instanceof ApiError && send.error.status === 412

  const missing = (action: Action) => [
    ...(action === 'APPROVE' && breaches.some((b) => !ids.includes(b.id)) ? ['Acknowledge every breach first'] : []),
    ...(needsComment(action, review) && !comment.trim() ? ['Write a comment first'] : []),
  ]
  return (
    <section aria-labelledby="decision">
      <h2 id="decision">Decision</h2>
      <p>
        <Badge {...reviewState(review)} />
      </p>
      <div role="status">{send.isSuccess && !changed && <p>{DONE[send.variables.action]}</p>}</div>
      {(stale || changed) && (
        <p role="alert" className="notice warn">
          <strong>This changed since you looked.</strong> {stale && 'Your decision was not recorded. '}
          Everything here is up to date now, so check it before you decide again.
        </p>
      )}
      {send.isError && !stale && (
        <Failure
          error={send.error}
          onRetry={
            send.error instanceof ApiError && send.error.status === 0 ? () => send.mutate(send.variables) : undefined
          }
          safe="It may still have been recorded. Trying again is safe: the same decision is never recorded twice."
        />
      )}
      {next.length === 0 ? (
        <p>Nothing is left to decide. A correction would be a new revision with its own review.</p>
      ) : (
        <form onSubmit={(e) => e.preventDefault()}>
          {canApprove && breaches.length > 0 && (
            <fieldset>
              <legend>Breaches to acknowledge before approving</legend>
              {breaches.map((b) => (
                <label key={b.id} className="check">
                  <input
                    type="checkbox"
                    checked={ids.includes(b.id)}
                    onChange={(e) =>
                      setGiven({
                        version: review.version,
                        ids: e.target.checked ? [...ids, b.id] : ids.filter((id) => id !== b.id),
                      })
                    }
                  />
                  {b.instrumentId} is {b.actualPct}% of the book, above the limit of {toPercent(b.limit ?? '')}%
                </label>
              ))}
              <p className="quiet">
                This records that you saw them. It does not waive them.{' '}
                <Link to={`/books/${book.id}/runs/${run.id}/risk`}>See the exact excess</Link>
              </p>
            </fieldset>
          )}
          {next[0] === 'PUBLISH' && (
            <p>
              This fixes the report as approved. It cannot be changed or withdrawn afterwards
              {breaches.length > 0 && ', and it shows the unresolved limit breach'}.
            </p>
          )}
          {next[0] !== 'PUBLISH' && mayDecide && (
            <label className="field">
              {decisions.some((d) => needsComment(d.action, review)) ? 'Comment' : 'Comment (optional)'}
              <textarea rows={3} maxLength={2000} value={comment} onChange={(e) => setComment(e.target.value)} />
            </label>
          )}
          {decisions.map((d) => {
            const reasons = d.allowed ? missing(d.action) : d.reasons.map((r) => r.message)
            return (
              <div key={d.action} className="decision">
                <button
                  type="button"
                  className={d.action === 'REJECT' ? undefined : 'primary'}
                  disabled={reasons.length > 0 || send.isPending}
                  aria-describedby={reasons.length > 0 ? `why-${d.action}` : undefined}
                  onClick={() =>
                    send.mutate({
                      action: d.action, version: review.version, comment: comment.trim(),
                      acknowledged: d.action === 'APPROVE' ? breaches.map((b) => b.id) : [],
                    })
                  }
                >
                  {BUTTON[d.action]}
                </button>
                {reasons.length > 0 && (
                  <ul id={`why-${d.action}`}>
                    {reasons.map((r) => (
                      <li key={r}>{r}</li>
                    ))}
                  </ul>
                )}
              </div>
            )
          })}
        </form>
      )}
    </section>
  )
}

const needsComment = (action: Action, review: Review) =>
  action === 'APPROVE' || action === 'REJECT' || (action === 'SUBMIT' && review.review === 'REJECTED')

function Receipt({ publication: p }: { publication: Publication }) {
  const { book } = useRun()
  return (
    <section aria-labelledby="published">
      <h2 id="published">Published report</h2>
      <dl>
        <Fact name="Report ID">
          <code>{p.id}</code>
        </Fact>
        <Fact name="Published">
          {utc(p.publishedAt)} by {p.publishedBy}
        </Fact>
        <Fact name="Approved by">{p.approvedBy}</Fact>
        <Fact name="Approved revision">{p.revision}</Fact>
        <Fact name="SHA-256 of the JSON">
          <code>{p.jsonSha256}</code>
        </Fact>
        <Fact name="SHA-256 of the page">
          <code>{p.htmlSha256}</code>
        </Fact>
      </dl>
      <p>
        <ReportLinks bookId={book.id} publication={p} />
      </p>
    </section>
  )
}

function History({ review }: { review: Review }) {
  return (
    <section aria-labelledby="history">
      <h2 id="history">Decision history</h2>
      {review.events.length === 0 ? (
        <p>Nobody has submitted this run yet.</p>
      ) : (
        <ol className="notes">
          {review.events.map((e) => (
            <li key={e.id}>
              <strong>{words(e.action)}</strong>{' '}
              <span className="quiet">
                {e.actor}, {utc(e.decidedAt)}
                {e.acknowledgedBreachIds.length > 0 && `, acknowledged ${e.acknowledgedBreachIds.length} limit breach`}
                {e.acknowledgedBreachIds.length > 1 && 'es'}
              </span>
              {e.comment && (
                <>
                  <br />
                  <span className="prose">{e.comment}</span>
                </>
              )}
            </li>
          ))}
        </ol>
      )}
    </section>
  )
}
