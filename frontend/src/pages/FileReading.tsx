import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Reading, type SessionFile } from '../api/client'
import { Answer, TableBox } from '../ui'

/** What an export says beside what Atlas makes of it. It is asked for when somebody opens it. */
export function ReadingDetails({ bookId, session, place, file, reading, queryKey, open: first }: {
  bookId: string
  session: string
  place: string
  file: SessionFile
  reading: NonNullable<SessionFile['reading']>
  queryKey: unknown[]
  open: boolean
}) {
  const [open, setOpen] = useState(first)
  const query = useQuery({
    queryKey,
    queryFn: ({ signal }) => api.reading(bookId, session, file.id, signal),
    enabled: open,
    staleTime: Infinity, // The file never changes, and every reading of it has its own key.
  })
  return (
    <details open={open} onToggle={(e) => setOpen(e.currentTarget.open)}>
      <summary>{place}: {file.name}, read with {reading.mapping}</summary>
      {!reading.current && (
        <p role="alert">The mapping or an instrument has changed since. Read the file again.</p>
      )}
      {reading.instruments.length > 0 && <p>Instruments found: {reading.instruments.join(', ')}.</p>}
      {open && (
        <Answer query={query} what="the rows of this file">
          {(r) => (
            <ReadRows reading={r} label={place}
              rejected="This session cannot be checked until they are corrected at the source or the mapping covers them." />
          )}
        </Answer>
      )}
    </details>
  )
}

export function ReadRows({ reading: r, label, rejected }: { reading: Reading; label: string; rejected: string }) {
  return (
    <>
      {r.rowsRejected > 0 && (
        <p role="alert">
          <strong>{r.rowsRejected} of {r.rowsSent} rows could not be read.</strong> {rejected}
        </p>
      )}
      <p>
        {r.rowsSent} {r.rowsSent === 1 ? 'row' : 'rows'} sent, {r.rowsMade} made, {r.rowsSkipped} passed over.{' '}
        {r.unusedColumns.length > 0
          ? <strong>Columns that nobody uses: {r.unusedColumns.join(', ')}.</strong>
          : 'Every column is used.'}
      </p>
      <TableBox label={`${label}: rows of the export`}>
        <table>
          <caption>The first rows, and all that were rejected or passed over.</caption>
          <thead>
            <tr>
              <th scope="col">Line</th>
              <th scope="col">As it was sent</th>
              <th scope="col">As Atlas reads it</th>
            </tr>
          </thead>
          <tbody>
            {r.rows.map((row) => (
              <tr key={row.row} className={row.causes.length > 0 ? 'rejected' : undefined}>
                <th scope="row">{row.line}</th>
                <td><Pairs names={r.originalColumns} values={row.cells} /></td>
                <td>
                  {row.skipped && `Passed over: ${row.skipped}`}
                  {row.causes.map((c, i) => (
                    <p key={i}><strong>Rejected.</strong> {c.column && `${c.column}: `}{c.message}.</p>
                  ))}
                  {row.made.map((m, i) => <Pairs key={i} names={r.columns} values={m.values} />)}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </TableBox>
    </>
  )
}

/** Empty cells are left out. Without a name for each value the values stand alone. */
function Pairs({ names, values }: { names: string[]; values: string[] }) {
  if (names.length !== values.length) return values.join(' | ')
  return (
    <ul className="pairs">
      {values.map((v, i) => v && <li key={i}><span className="quiet">{names[i]}</span> {v}</li>)}
    </ul>
  )
}
