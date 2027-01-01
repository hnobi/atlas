import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { api, ApiError, type NewFile, type Preview, type SessionFile, type SessionFiles, type SessionPlace, type Statement } from '../api/client'
import { useBook } from '../App'
import { utc, words } from '../format'
import { keys, useSubject } from '../session'
import { Answer, Badge, Failure, PageTitle, TableBox } from '../ui'
import { ReadingDetails } from './FileReading'
import { PreviewResult, Receipt, Refusal } from './ImportPage'

const DATE = /^\d{4}-\d{2}-\d{2}$/
const placeName = (p: Pick<SessionPlace, 'role' | 'session'>) => `${words(p.role)}, ${p.session}`

/** The browser's field has no zone. It is labelled UTC, and seconds are left out when they are zero. */
const instant = (local: string) => (local ? `${local.length === 16 ? `${local}:00` : local}Z` : undefined)

/** Collects what one session needs, file by file, without a manifest. */
export function DataPage() {
  const book = useBook()
  const subject = useSubject()
  const [params, setParams] = useSearchParams()
  const allowed = book.roles.includes('OPERATIONS')
  const sessions = useQuery({
    queryKey: [...keys.book(subject, book.id), 'sessions'],
    queryFn: ({ signal }) => api.sessionsToCollect(book.id, signal),
    enabled: allowed,
  })
  const chosen = params.get('session') ?? ''
  const session = DATE.test(chosen) ? chosen : undefined

  if (!allowed) {
    return (
      <>
        <PageTitle>Session files</PageTitle>
        <p>Loading files needs the Operations role on this book.</p>
      </>
    )
  }
  const offered = [...new Set([...(sessions.data?.open ?? []).map((o) => o.closingDate), sessions.data?.next ?? []].flat())]
  return (
    <>
      <PageTitle>Session files</PageTitle>
      <p>
        Add the files of one session as they arrive. They become an import for {book.name} once all of them are there and
        checked.
      </p>
      <label className="field">
        Closing session
        <input type="date" value={session ?? ''} onChange={(e) => setParams(e.target.value ? { session: e.target.value } : {})} />
      </label>
      {sessions.isError && <Failure error={sessions.error} onRetry={() => void sessions.refetch()} />}
      {offered.length > 0 && (
        <p>
          {offered.map((date) => (
            <button type="button" key={date} onClick={() => setParams({ session: date })} disabled={date === session}>
              {date}
              {date === sessions.data?.next ? ', next' : ', started'}
            </button>
          ))}
        </p>
      )}
      {session && <Session key={session} bookId={book.id} session={session} />}
    </>
  )
}

/** A file that the server did not take, and why. */
interface Refused {
  added: NewFile
  error: Error
}

function Session({ bookId, session }: { bookId: string; session: string }) {
  const subject = useSubject()
  const client = useQueryClient()
  const key = keys.session(subject, bookId, session)
  const files = useQuery({ queryKey: key, queryFn: ({ signal }) => api.sessionFiles(bookId, session, signal) })
  const [imported, setImported] = useState<{ manifestId: string; preview: Preview }>()

  function done(manifestId: string, preview: Preview) {
    setImported({ manifestId, preview })
    void client.invalidateQueries({ queryKey: keys.books(subject) })
    void client.invalidateQueries({ queryKey: keys.book(subject, bookId) })
  }
  if (imported) return <Receipt bookId={bookId} {...imported} />
  return (
    <Answer query={files} what="the files of this session">
      {(data) => <Collected bookId={bookId} session={session} data={data} onImported={done} />}
    </Answer>
  )
}

function Collected({ bookId, session, data, onImported }: {
  bookId: string
  session: string
  data: SessionFiles
  onImported: (manifestId: string, preview: Preview) => void
}) {
  const subject = useSubject()
  const client = useQueryClient()
  const key = keys.session(subject, bookId, session)
  const again = () => client.invalidateQueries({ queryKey: key })
  const [refused, setRefused] = useState<Refused[]>([])

  const add = useMutation({
    // One after the other, so each is stored or refused on its own.
    mutationFn: async (all: NewFile[]) => {
      const failed: Refused[] = []
      for (const added of all) {
        try {
          await api.addFile(bookId, session, added)
        } catch (e) {
          if (e instanceof ApiError && e.status === 401) throw e
          failed.push({ added, error: e as Error })
        }
      }
      return failed
    },
    onSuccess: (failed, all) =>
      setRefused((before) => [...before.filter((r) => !all.some((a) => a.file === r.added.file)), ...failed]),
    onSettled: again,
  })
  // One at a time, because each needs the version that the one before left.
  const change = useMutation({
    mutationFn: (work: (version: string) => Promise<SessionFiles>) => work(data.version),
    onSuccess: (now) => client.setQueryData(key, now),
    onError: again,
  })
  const check = useMutation({
    mutationFn: () => api.checkSession(bookId, session, data.version),
    onSettled: again,
  })
  const busy = add.isPending || change.isPending || check.isPending
  const missing = data.places.filter((p) => !p.file)
  const unstated = data.places.filter((p) => p.file && !isEnough(p.file))
  const unread = data.places.filter((p) => p.file?.reading && !isRead(p.file))
  const waiting = [
    missing.length > 0 && `${missing.length} ${missing.length === 1 ? 'file is' : 'files are'} missing`,
    unstated.length > 0 && `${unstated.length} ${unstated.length === 1 ? 'file needs' : 'files need'} details`,
    unread.length > 0 && `${unread.length} ${unread.length === 1 ? 'file could' : 'files could'} not be read in full`,
  ].filter(Boolean)
  return (
    <>
      <AddFiles data={data} busy={busy} onAdd={(all) => add.mutate(all)} />
      {add.isPending && <p role="status">Uploading…</p>}
      {add.isError && <Failure error={add.error} />}
      {refused.map((r) => (
        <NotTaken key={r.added.file.name + r.added.key} refused={r} data={data} busy={busy}
          onAdd={(added) => add.mutate([added])} onDrop={() => setRefused((all) => all.filter((x) => x !== r))} />
      ))}

      <section aria-labelledby="needed">
        <h2 id="needed">Files from {data.openingDate} to {data.closingDate}</h2>
        <TableBox label="Files of this session">
          <table>
            <thead>
              <tr>
                <th scope="col">Input</th>
                <th scope="col">Session</th>
                <th scope="col">State</th>
                <th scope="col">File</th>
                <th scope="col">Received</th>
                <th scope="col">Action</th>
              </tr>
            </thead>
            <tbody>
              {data.places.map((p) => (
                <tr key={p.importName}>
                  <th scope="row">{words(p.role)}</th>
                  <td>{p.session}</td>
                  <td>
                    {!p.file ? <Badge text="Missing" tone="warn" />
                      : p.file.reading && !p.file.reading.current ? <Badge text="Read it again" tone="bad" />
                      : !isRead(p.file) ? <Badge text="Rows rejected" tone="bad" />
                      : isEnough(p.file) ? <Badge text="Ready" tone="good" /> : <Badge text="Needs details" tone="warn" />}
                  </td>
                  <td>{p.file?.name ?? '–'}</td>
                  <td>
                    {p.file ? `${utc(p.file.receivedAt)} by ${p.file.uploadedBy}` : '–'}
                    {p.file?.arrivedBefore && ` (same content first came ${utc(p.file.arrivedBefore)})`}
                  </td>
                  <td>
                    {p.file?.reading && !isRead(p.file) && (
                      <button type="button" disabled={busy} aria-label={`Read again: ${placeName(p)}`}
                        onClick={() => change.mutate((version) => api.readAgain(bookId, session, p.file!.id, version))}>
                        Read again
                      </button>
                    )}
                    {p.file && (
                      <button type="button" disabled={busy} aria-label={`Take out ${placeName(p)}`}
                        onClick={() => change.mutate((version) => api.removeFile(bookId, session, p.file!.id, version))}>
                        Take out
                      </button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </TableBox>
      </section>

      {change.isError && <Failure error={change.error} safe="Nothing was lost. Look at the files and try again." />}
      {data.places.some((p) => p.file?.reading) && (
        <section aria-labelledby="layouts">
          <h2 id="layouts">Files in another layout</h2>
          <p>Atlas made its own rows from these exports. Compare a few of them, and look at the columns that nobody uses.</p>
          {unread.length > 0 && (
            <p>
              If a name is unknown, <Link to="../instruments">say which instrument it is</Link>. Once another person has
              confirmed that, read the file again.
            </p>
          )}
          {data.places.map((p) => p.file?.reading && (
            <ReadingDetails key={p.file.id} bookId={bookId} session={session} place={placeName(p)} file={p.file}
              reading={p.file.reading} queryKey={[...key, 'reading', p.file.id, JSON.stringify(p.file.reading)]} open={!isRead(p.file)} />
          ))}
        </section>
      )}
      {data.places.some((p) => p.file) && (
        <section aria-labelledby="details">
          <h2 id="details">What the sources state</h2>
          <p>
            Enter only what the source itself says, and leave the rest empty. Atlas compares it with the file, and tells
            the reviewer what was not stated.
          </p>
          {data.places.map((p) => p.file && (
            // Starts again if someone else changed these details in the meantime.
            <Details key={p.file.id + JSON.stringify(stated(p.file))} place={p} file={p.file} data={data} busy={busy}
              onSave={(body) => change.mutate((version) => api.stateFile(bookId, session, p.file!.id, version, body))} />
          ))}
        </section>
      )}

      <section aria-labelledby="check">
        <h2 id="check">Check and import</h2>
        <button type="button" aria-describedby="check-reason" disabled={!data.ready || busy} onClick={() => check.mutate()}>
          {check.isPending ? 'Checking…' : 'Check this session'}
        </button>
        <p id="check-reason" className="quiet">{data.ready ? 'The time of the check becomes the knowledge cutoff.' : `${waiting.join(', and ')}.`}</p>
        {check.isError && <Refusal error={check.error} onRetry={() => check.mutate()} safe="Nothing was imported. Check again." />}
      </section>
      {/* An answer about other files than those above must not stay. */}
      {check.data && check.data.version === data.version && (
        <>
          <PreviewResult preview={check.data.preview} />
          {check.data.preview.accepted && (
            <Confirm key={check.data.version} bookId={bookId} session={session} version={check.data.version}
              onImported={(id) => onImported(id, check.data.preview)} onChanged={() => void again()} />
          )}
        </>
      )}
    </>
  )
}

function AddFiles({ data, busy, onAdd }: { data: SessionFiles; busy: boolean; onAdd: (all: NewFile[]) => void }) {
  const [source, setSource] = useState('')
  const [exported, setExported] = useState('')
  return (
    <section aria-labelledby="add">
      <h2 id="add">Add files</h2>
      <datalist id="sources">
        {data.sources.map((s) => (
          <option key={s.name} value={s.name} />
        ))}
      </datalist>
      <label className="field">
        Source of these files, if they share one
        <input list="sources" maxLength={200} value={source} onChange={(e) => setSource(e.target.value)} />
      </label>
      <label className="field">
        Exported at, in UTC, if they share it
        <input type="datetime-local" step={1} value={exported} onChange={(e) => setExported(e.target.value)} />
      </label>
      <label className="field">
        CSV files
        <input type="file" multiple accept=".csv" disabled={busy}
          onChange={(e) => {
            const chosen = Array.from(e.target.files ?? [])
            e.target.value = '' // So that the same file can be chosen again after a correction.
            if (chosen.length > 0) {
              onAdd(chosen.map((file) => ({
                key: crypto.randomUUID(), file, producingSystem: source.trim() || undefined, exportedAt: instant(exported),
              })))
            }
          }} />
      </label>
    </section>
  )
}

/** Says why, and lets the person decide where the file belongs if that was the question. */
function NotTaken({ refused, data, busy, onAdd, onDrop }: {
  refused: Refused
  data: SessionFiles
  busy: boolean
  onAdd: (added: NewFile) => void
  onDrop: () => void
}) {
  const { added, error } = refused
  const [place, setPlace] = useState('')
  const code = error instanceof ApiError ? error.code : ''
  const noAnswer = error instanceof ApiError && (error.status === 0 || error.status >= 500)
  const chosen = data.places.find((p) => p.importName === place)
  return (
    <section aria-label={`Not added: ${added.file.name}`}>
      <p role="alert">
        <strong>{added.file.name} was not added.</strong> {error.message}.
      </p>
      {(code === 'PLACE_UNCLEAR' || code === 'PLACE_TAKEN') && (
        <>
          <label className="field">
            Use {added.file.name} as
            <select value={place} onChange={(e) => setPlace(e.target.value)}>
              <option value="">Choose</option>
              {data.places.map((p) => (
                <option key={p.importName} value={p.importName}>
                  {placeName(p)}
                  {p.file ? `, instead of ${p.file.name}` : ''}
                </option>
              ))}
            </select>
          </label>
          <button type="button" disabled={!chosen || busy}
            onClick={() => chosen && onAdd({
              ...added, key: crypto.randomUUID(), place: { role: chosen.role, session: chosen.session }, replaces: chosen.file?.id,
            })}>
            Use it
          </button>{' '}
        </>
      )}
      {code === 'UNKNOWN_COLUMNS' && (
        <p>If the source sends its files like this, <Link to="../mappings">look at its mappings</Link>.</p>
      )}
      {code === 'MAPPING_UNCLEAR' && (
        <p>
          Read it with:{' '}
          {data.mappings.filter((m) => error.message.split(/[:,] /).includes(m.name)).map((m) => (
            <button type="button" key={m.name} disabled={busy}
              onClick={() => onAdd({ ...added, key: crypto.randomUUID(), mapping: m.name })}>
              {m.name}, {words(m.role).toLowerCase()} of {m.source}
            </button>
          ))}
        </p>
      )}
      {noAnswer && <button type="button" disabled={busy} onClick={() => onAdd(added)}>Try again</button>}{' '}
      <button type="button" onClick={onDrop}>Leave it out</button>
    </section>
  )
}

/** The rest may be something that the source does not state. */
const isEnough = (f: SessionFile) => f.producingSystem !== undefined && (f.complete || f.completeConfirmedBy !== undefined)

/** A file with Atlas's own columns is judged by the check. */
const isRead = (f: SessionFile) => !f.reading || (f.reading.current && f.reading.rowsRejected === 0)

const stated = (f: SessionFile) =>
  [f.producingSystem, f.exportId, f.exportedAt, f.rowCount, f.complete, f.completeConfirmedBy]

function Details({ place, file, data, busy, onSave }: {
  place: SessionPlace
  file: SessionFile
  data: SessionFiles
  busy: boolean
  onSave: (body: Statement) => void
}) {
  const before = file.exportedAt?.slice(0, 19).replace('Z', '') ?? ''
  const [source, setSource] = useState(file.producingSystem ?? '')
  const [exportId, setExportId] = useState(file.exportId ?? '')
  const [exported, setExported] = useState(before)
  const [rows, setRows] = useState(file.rowCount?.toString() ?? '')
  const [says, setSays] = useState(file.complete ? 'source' : file.completeConfirmedBy ? 'person' : '')
  const list = `sources-${place.importName}`
  return (
    <details open={!isEnough(file)}>
      <summary>{placeName(place)}: {file.name}</summary>
      <form
        className="statement"
        aria-label={placeName(place)}
        onSubmit={(e) => {
          e.preventDefault()
          onSave({
            producingSystem: source.trim() || undefined,
            exportId: exportId.trim() || undefined,
            exportedAt: exported === before ? file.exportedAt : instant(exported), // Keeps fractions it cannot show.
            rowCount: rows === '' ? undefined : Number(rows),
            complete: says === 'source',
            confirmComplete: says === 'person',
          })
        }}
      >
        <datalist id={list}>
          {data.sources.filter((s) => s.roles.includes(place.role)).map((s) => (
            <option key={s.name} value={s.name} />
          ))}
        </datalist>
        <label className="field">
          Source
          {/* The mapping belongs to one source, so that is decided. */}
          <input list={list} maxLength={200} value={source} readOnly={file.reading !== undefined} onChange={(e) => setSource(e.target.value)} />
        </label>
        <label className="field">
          Export ID
          <input maxLength={200} value={exportId} onChange={(e) => setExportId(e.target.value)} />
        </label>
        <label className="field">
          Exported at, in UTC
          <input type="datetime-local" step={1} value={exported} onChange={(e) => setExported(e.target.value)} />
        </label>
        <label className="field">
          Rows, as the source states them
          <input type="number" min={0} max={1000000} step={1} value={rows} onChange={(e) => setRows(e.target.value)} />
        </label>
        <fieldset>
          <legend>Is the file complete?</legend>
          <label className="check">
            <input type="radio" name={`complete-${place.importName}`} checked={says === 'source'} onChange={() => setSays('source')} />
            The source states that it is
          </label>
          <label className="check">
            <input type="radio" name={`complete-${place.importName}`} checked={says === 'person'} onChange={() => setSays('person')} />
            The source does not say, and{' '}
            {file.completeConfirmedBy ? `${file.completeConfirmedBy} has checked it` : 'I have checked it. My name is recorded'}
          </label>
        </fieldset>
        <button type="submit" disabled={busy}>Save details</button>
      </form>
    </details>
  )
}

function Confirm({ bookId, session, version, onImported, onChanged }: {
  bookId: string
  session: string
  version: string
  onImported: (manifestId: string) => void
  onChanged: () => void
}) {
  const [key] = useState(() => crypto.randomUUID())
  const [why, setWhy] = useState('')
  const confirm = useMutation({
    mutationFn: () => api.confirmSession(bookId, session, key, version, why.trim()),
    onSuccess: (done) => onImported(done.manifestId),
    onError: (e) => {
      if (e instanceof ApiError && e.status === 412) onChanged()
    },
  })
  return (
    <section aria-labelledby="commit">
      <h2 id="commit">Import this session</h2>
      <label className="field">
        Reason, if this corrects an earlier import
        {/* An unanswered request can only be repeated as it was. */}
        <textarea rows={2} maxLength={4000} value={why} disabled={confirm.isPending || confirm.isError}
          onChange={(e) => setWhy(e.target.value)} />
      </label>
      <button type="button" className="primary" disabled={confirm.isPending} onClick={() => confirm.mutate()}>
        {confirm.isPending ? 'Importing…' : 'Import'}
      </button>
      {confirm.isError && (
        <Refusal error={confirm.error} onRetry={() => confirm.mutate()}
          safe="It may still have been imported. Trying again is safe: the same request is never stored twice." />
      )}
    </section>
  )
}
