import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { api, type InstrumentItem, type InstrumentVersion, type UnknownInstrument } from '../api/client'
import { useBook } from '../App'
import { SCHEMES } from '../mapping'
import { keys, useSubject } from '../session'
import { Answer, Badge, PageTitle, TableBox } from '../ui'

export function useInstruments() {
  const book = useBook()
  const subject = useSubject()
  return useQuery({
    queryKey: [...keys.book(subject, book.id), 'instruments'],
    queryFn: ({ signal }) => api.instruments(book.id, signal),
    enabled: book.roles.includes('OPERATIONS'),
  })
}

export const INSTRUMENTS_FIXED = 'Instruments are for every book of the organisation. Changing them needs the Operations role on all of them.'

type Identifier = InstrumentVersion['identifiers'][number]

/** As people say it, such as "Ticker AAPL at XNAS". */
export const nameText = (i: Pick<Identifier, 'scheme' | 'value' | 'venue' | 'source'>) =>
  `${SCHEMES[i.scheme]} ${i.value}${i.venue ? ` at ${i.venue}` : ''}${i.source ? `, ${i.source}` : ''}`

const shown = (i: InstrumentItem) => (i.current ?? i.proposed)!

const MOST = 200

/** Every instrument with its names, and first of all the names that nobody knows yet. */
export function InstrumentsPage() {
  const book = useBook()
  const instruments = useInstruments()
  const [wanted, setWanted] = useState('')
  if (!book.roles.includes('OPERATIONS')) {
    return (
      <>
        <PageTitle>Instruments</PageTitle>
        <p>Instruments need the Operations role on this book.</p>
      </>
    )
  }
  return (
    <>
      <PageTitle>Instruments</PageTitle>
      <p>
        Sources call the same share by different names. Here one person says which names belong together, and another
        confirms it. Atlas never creates an instrument by itself.
      </p>
      <Answer query={instruments} what="the instruments">
        {(data) => {
          const words = wanted.toLowerCase().split(/\s+/).filter(Boolean)
          const found = data.items.filter((i) => {
            const text = [i.instrumentId, ...[i.current, i.proposed].flatMap((v) => (v ? [v.name, v.issuer, ...v.identifiers.map((n) => n.value)] : []))].join(' ').toLowerCase()
            return words.every((w) => text.includes(w))
          })
          return (
            <>
              {!data.mayChange && <p className="notice">{INSTRUMENTS_FIXED}</p>}
              {data.unknown.length > 0 && <Unknown unknown={data.unknown} mayChange={data.mayChange} />}
              <h2>All instruments</h2>
              {data.mayChange && <p><Link className="button" to="new">Propose an instrument</Link></p>}
              {data.items.length === 0 ? <p>There is no instrument yet. Files have to use one name for each share.</p> : (
                <>
                  <label className="field">
                    Search by name, issuer or identifier
                    <input type="search" value={wanted} onChange={(e) => setWanted(e.target.value)} />
                  </label>
                  <p role="status">{found.length} of {data.items.length} {found.length > MOST && `, and the first ${MOST} are shown`}</p>
                  <TableBox label="Instruments">
                    <table>
                      <thead>
                        <tr>
                          <th scope="col">ID</th>
                          <th scope="col">State</th>
                          <th scope="col">Name</th>
                          <th scope="col">Issuer</th>
                          <th scope="col">Known as</th>
                        </tr>
                      </thead>
                      <tbody>
                        {found.slice(0, MOST).map((i) => (
                          <tr key={i.instrumentId}>
                            <th scope="row"><Link to={i.instrumentId}>{i.instrumentId}</Link></th>
                            <td>
                              {i.current && <Badge text="In use" tone="good" />}
                              {i.proposed && <Badge text={i.current ? 'Change proposed' : 'Proposed'} tone="warn" />}
                            </td>
                            <td>{shown(i).name}</td>
                            <td>{shown(i).issuer}</td>
                            <td>{shown(i).identifiers.map(nameText).join('; ')}</td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </TableBox>
                </>
              )}
            </>
          )
        }}
      </Answer>
    </>
  )
}

function Unknown({ unknown, mayChange }: { unknown: UnknownInstrument[]; mayChange: boolean }) {
  const { id } = useBook()
  return (
    <section aria-labelledby="unknown">
      <h2 id="unknown">Names that wait for a decision</h2>
      <p>Files of open sessions have these names, and no confirmed instrument had them on that day.</p>
      <TableBox label="Unknown names">
        <table>
          <thead>
            <tr>
              <th scope="col">Name in the file</th>
              <th scope="col">Day</th>
              <th scope="col">File</th>
              <th scope="col">What to do</th>
            </tr>
          </thead>
          <tbody>
            {unknown.map((u, i) => (
              <tr key={i}>
                <th scope="row">{nameText(u)}</th>
                <td>{u.day}</td>
                <td>{u.file}</td>
                <td>
                  {u.found ? <Link to={`/books/${id}/data?session=${u.session}`}>Known now. Read the file again</Link>
                    : mayChange ? <Link to={`new?${new URLSearchParams({ scheme: u.scheme, value: u.value, venue: u.venue ?? '', source: u.source ?? '', day: u.day })}`}>Say which instrument it is</Link>
                    : 'Waits for somebody who may change instruments'}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </TableBox>
    </section>
  )
}
