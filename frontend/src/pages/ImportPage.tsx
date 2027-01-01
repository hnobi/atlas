import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router'
import { api, ApiError, type Batch, type FileSet, type Preview, type Problem } from '../api/client'
import { useBook } from '../App'
import { problemsCsv, utc, words } from '../format'
import { keys, useSubject } from '../session'
import { Fact, Failure, Loading, PageTitle, TableBox } from '../ui'

export function ImportPage() {
  const book = useBook()
  const [set, setSet] = useState<FileSet>()
  const [message, setMessage] = useState('')

  if (!book.roles.includes('OPERATIONS')) {
    return (
      <>
        <PageTitle>Import</PageTitle>
        <p>Importing needs the Operations role on this book.</p>
      </>
    )
  }

  function choose(chosen: File[]) {
    const manifest = chosen.find((f) => f.name === 'manifest.json')
    setSet(
      manifest && chosen.length > 1
        ? { key: crypto.randomUUID(), manifest, files: chosen.filter((f) => f !== manifest) }
        : undefined,
    )
    setMessage(
      chosen.length === 0 || (manifest && chosen.length > 1)
        ? ''
        : manifest
          ? 'Choose the files that manifest.json names as well.'
          : 'Choose manifest.json as well. It says what every other file is.',
    )
  }

  return (
    <>
      <PageTitle>Import</PageTitle>
      <p>Choose one complete set for {book.name}. Checking it stores nothing.</p>
      <label className="field">
        Files, including manifest.json
        <input
          type="file"
          multiple
          accept=".json,.csv"
          onChange={(e) => choose(Array.from(e.target.files ?? []))}
        />
      </label>
      {message && <p role="alert">{message}</p>}
      {/* The key makes a new choice start again, so an answer about the old files cannot appear. */}
      {set && <ChosenSet key={set.key} bookId={book.id} set={set} />}
    </>
  )
}

function ChosenSet({ bookId, set }: { bookId: string; set: FileSet }) {
  const subject = useSubject()
  const client = useQueryClient()
  const [confirmed, setConfirmed] = useState(false)
  const [why, setWhy] = useState('')
  const preview = useMutation({ mutationFn: () => api.preview(bookId, set) })
  const commit = useMutation({
    mutationFn: () => api.importSet(bookId, set, why.trim()),
    onSuccess: () => {
      void client.invalidateQueries({ queryKey: keys.books(subject) })
      void client.invalidateQueries({ queryKey: keys.book(subject, bookId) })
    },
  })

  if (commit.data && preview.data) {
    return <Receipt bookId={bookId} manifestId={commit.data.manifestId} preview={preview.data} />
  }
  const reason = !preview.data?.accepted
    ? 'Nothing can be imported until every problem above is corrected at the source.'
    : !confirmed
      ? 'Confirm the row counts first.'
      : ''
  return (
    <>
      <button type="button" onClick={() => preview.mutate()} disabled={preview.isPending || commit.isPending}>
        Check {set.files.length + 1} files
      </button>
      {preview.isPending && <Loading what="the check" />}
      {preview.isError && (
        <Refusal error={preview.error} onRetry={() => preview.mutate()} safe="Nothing was stored. Check again." />
      )}
      {preview.data && (
        <>
          <PreviewResult preview={preview.data} />
          <section aria-labelledby="commit">
            <h2 id="commit">Import this set</h2>
            {preview.data.accepted && (
              <>
                <label className="field">
                  Reason, if this corrects an earlier import
                  <textarea
                    rows={2}
                    maxLength={4000}
                    value={why}
                    // An unanswered request can only be repeated as it was.
                    disabled={commit.isPending || commit.isError}
                    onChange={(e) => setWhy(e.target.value)}
                  />
                </label>
                <label className="check">
                  <input type="checkbox" checked={confirmed} onChange={(e) => setConfirmed(e.target.checked)} />
                  The row counts above match the source exports
                </label>
              </>
            )}
            <button
              type="button"
              className="primary"
              aria-describedby="commit-reason"
              disabled={reason !== '' || commit.isPending}
              onClick={() => commit.mutate()}
            >
              {commit.isPending ? 'Importing…' : 'Import'}
            </button>
            <p id="commit-reason" className="quiet">
              {reason}
            </p>
            {commit.isError && (
              <Refusal
                error={commit.error}
                onRetry={() => commit.mutate()}
                safe="It may still have been imported. Trying again is safe: the same request is never stored twice."
              />
            )}
          </section>
        </>
      )}
    </>
  )
}

/** A refusal that comes with problems lists them. Trying again only helps if no answer came, or it failed. */
export function Refusal({ error, onRetry, safe }: { error: Error; onRetry: () => void; safe: string }) {
  const known = error instanceof ApiError ? error : undefined
  const canRetry = known !== undefined && (known.status === 0 || known.status >= 500)
  return (
    <>
      <Failure error={error} onRetry={canRetry ? onRetry : undefined} safe={safe} />
      {known && known.problems.length > 0 && <Problems problems={known.problems} />}
    </>
  )
}

export function PreviewResult({ preview }: { preview: Preview }) {
  const heading = useRef<HTMLHeadingElement>(null)
  useEffect(() => heading.current?.focus(), [preview])
  return (
    <section aria-labelledby="result">
      <h2 id="result" ref={heading} tabIndex={-1}>
        {preview.accepted
          ? 'No problems found'
          : `${preview.problems.length} ${preview.problems.length === 1 ? 'problem' : 'problems'} found`}
      </h2>
      <dl>
        <Fact name="Book">
          {preview.book} ({preview.organisation})
        </Fact>
        <Fact name="Opening session">{preview.openingDate}</Fact>
        <Fact name="Closing session">{preview.closingDate}</Fact>
        <Fact name="Exchange time zone">{preview.timeZone}</Fact>
        <Fact name="Knowledge cutoff">{utc(preview.knowledgeCutoff)}</Fact>
        <Fact name="Control profile">{words(preview.profile)}</Fact>
        <Fact name="Events outside the period">{preview.excludedEvents}</Fact>
      </dl>
      {preview.problems.length > 0 && <Problems problems={preview.problems} />}
      <h3>Files</h3>
      <TableBox label="Files">
        <table>
          <thead>
            <tr className="groups">
              <th scope="colgroup" colSpan={3}>Used as</th>
              <th scope="colgroup" colSpan={3}>Stated by the source</th>
              <th scope="colgroup" colSpan={5}>Found in the file</th>
              <th scope="col">Read with</th>
            </tr>
            <tr>
              <th scope="col">Role</th>
              <th scope="col">Session</th>
              <th scope="col">From</th>
              <th scope="col">Rows</th>
              <th scope="col">Exported</th>
              <th scope="col">Complete</th>
              <th scope="col">Read</th>
              <th scope="col">Accepted</th>
              <th scope="col">Rejected</th>
              <th scope="col">Basis</th>
              <th scope="col">File</th>
              <th scope="col">Mapping</th>
            </tr>
          </thead>
          <tbody>
            {preview.batches.map((b) => (
              <tr key={b.file}>
                <th scope="row">{words(b.role)}</th>
                <td>{b.session}</td>
                <td>{b.producingSystem}</td>
                <td className="number">{b.rowsDeclared ?? 'Not stated'}</td>
                <td>{b.exportedAt ? utc(b.exportedAt) : 'Not stated'}</td>
                <td>{b.statedComplete ? 'Yes' : b.completeConfirmedBy ? `Only by ${b.completeConfirmedBy}` : 'Not stated'}</td>
                <td className="number">{b.rowsRead ?? 'Unreadable'}</td>
                <td className="number">{b.rowsAccepted ?? '–'}</td>
                <td className={b.rowsRejected ? 'number wrong' : 'number'}>{b.rowsRejected ?? '–'}</td>
                <td>{b.basis.map(words).join(', ') || '–'}</td>
                <td>{b.file}</td>
                <td><code>{b.mappingVersion}</code></td>
              </tr>
            ))}
          </tbody>
        </table>
      </TableBox>
      <h3>Rows</h3>
      {preview.batches.map((b) => (
        <BatchRows key={b.file} batch={b} />
      ))}
    </section>
  )
}

export function BatchRows({ batch }: { batch: Batch }) {
  if (batch.rowsRead === undefined) return null
  const hidden = batch.rowsRead - batch.rows.length
  return (
    <details open={(batch.rowsRejected ?? 0) > 0}>
      <summary>
        {batch.file}: {batch.rowsRead} {batch.rowsRead === 1 ? 'row' : 'rows'}
        {batch.rowsRejected ? `, ${batch.rowsRejected} rejected` : ''}
      </summary>
      {batch.rows.length > 0 && (
        <TableBox label={`Rows of ${batch.file}`}>
          <table>
            <thead>
              <tr>
                <th scope="col">Row</th>
                {batch.columns.map((c) => (
                  <th scope="col" key={c}>
                    {c}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {batch.rows.map((r) => (
                <tr key={r.row}>
                  <th scope="row">{r.row}</th>
                  {r.values.length === 0 && <td colSpan={batch.columns.length || 1}>Wrong number of fields</td>}
                  {r.values.map((v, i) => {
                    const wrong = r.errorColumns.includes(batch.columns[i] ?? '')
                    return (
                      <td key={batch.columns[i]} className={wrong ? 'wrong' : undefined}>
                        {wrong && <strong>Error: </strong>}
                        {v}
                      </td>
                    )
                  })}
                </tr>
              ))}
            </tbody>
          </table>
        </TableBox>
      )}
      {hidden > 0 && <p className="quiet">{hidden} more {hidden === 1 ? 'row is' : 'rows are'} not shown.</p>}
    </details>
  )
}

function Problems({ problems }: { problems: Problem[] }) {
  function download() {
    const url = URL.createObjectURL(new Blob([problemsCsv(problems)], { type: 'text/csv' }))
    const link = document.createElement('a')
    link.href = url
    link.download = 'atlas-problems.csv'
    link.click()
    URL.revokeObjectURL(url)
  }
  return (
    <>
      <TableBox label="Problems">
        <table>
          <thead>
            <tr>
              <th scope="col">File</th>
              <th scope="col">Row</th>
              <th scope="col">Column</th>
              <th scope="col">Problem</th>
              <th scope="col">Code</th>
            </tr>
          </thead>
          <tbody>
            {problems.map((p, i) => (
              <tr key={i}>
                <td>{p.file ?? 'Whole set'}</td>
                <td className="number">{p.row ?? '–'}{p.originalRow !== undefined && `, from row ${p.originalRow} of the export`}</td>
                <td>{p.field ?? '–'}</td>
                <td>{p.message}</td>
                <td>{p.code}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </TableBox>
      <button type="button" onClick={download}>
        Download problem list (no values)
      </button>
    </>
  )
}

export function Receipt({ bookId, manifestId, preview }: { bookId: string; manifestId: string; preview: Preview }) {
  const subject = useSubject()
  const heading = useRef<HTMLHeadingElement>(null)
  useEffect(() => heading.current?.focus(), [])
  const stored = useQuery({
    queryKey: [...keys.book(subject, bookId), 'import', manifestId],
    queryFn: ({ signal }) => api.importOf(bookId, manifestId, signal),
  })
  const rows = preview.batches.reduce((sum, b) => sum + (b.rowsAccepted ?? 0), 0)
  return (
    <section aria-labelledby="receipt">
      <h2 id="receipt" ref={heading} tabIndex={-1}>
        Imported
      </h2>
      <p>
        {preview.batches.length} files with {rows} accepted rows and 0 rejected, for the session closing{' '}
        {preview.closingDate}.
      </p>
      <p className="quiet">Import ID {manifestId}</p>
      {stored.isError && <Failure error={stored.error} onRetry={() => void stored.refetch()} />}
      {stored.data && (
        <p>
          {!stored.data.runId
            ? stored.data.repeated
              ? 'These exact files were imported before and replaced since. Once an analyst calculates them they become the current revision again, and need a new review.'
              : 'It is waiting for an analyst to calculate it.'
            : stored.data.runSuperseded
              ? 'These files have been replaced since. The corrected run is the current one.'
              : 'These exact files were already imported and calculated. Nothing changed.'}
        </p>
      )}
      <Link to="../runs" relative="path">
        Go to the review queue
      </Link>
    </section>
  )
}
