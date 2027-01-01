import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { api, ApiError, type InstrumentVersion } from '../api/client'
import { useBook } from '../App'
import { utc } from '../format'
import { keys, useSubject } from '../session'
import { Answer, Badge, Failure, PageTitle, TableBox } from '../ui'
import { INSTRUMENTS_FIXED, nameText } from './InstrumentsPage'

export function useInstrument(instrumentId: string, enabled = true) {
  const book = useBook()
  const subject = useSubject()
  return useQuery({
    queryKey: [...keys.book(subject, book.id), 'known-instrument', instrumentId],
    queryFn: ({ signal }) => api.knownInstrument(book.id, instrumentId, signal),
    enabled,
  })
}

/** Everything a version says, line by line, so that two can be compared. */
function lines(v: InstrumentVersion): [what: string, says: string][] {
  return [
    ['Name', v.name],
    ['Kind', v.assetClass === 'ETF' ? 'Exchange-traded fund' : 'Share'],
    ['Issuer', v.issuer],
    ['Country', v.country ?? 'Not stated'],
    ...v.listings.map((l): [string, string] => [`Trades at ${l.venue}`,
      `${l.currency}, prices in ${l.priceUnit === 'GBX' ? 'pence' : l.priceUnit}${l.primary ? '. Prices are taken from here' : ''}`]),
    ...v.identifiers.map((i): [string, string] => [nameText(i), `from ${i.validFrom}${i.validTo ? ` to ${i.validTo}` : ''}`]),
  ]
}

/** One instrument, what somebody proposes to change, and every version there was. */
export function InstrumentPage() {
  const book = useBook()
  const { instrumentId = '' } = useParams()
  const instrument = useInstrument(instrumentId)
  return (
    <>
      <PageTitle>{instrumentId}</PageTitle>
      <Answer query={instrument} what="this instrument">
        {({ versions, mayChange }) => {
          const latest = versions[0]!
          const used = versions.find((v) => v.confirmedBy)
          const proposed = latest.confirmedBy ? undefined : latest
          const said = proposed && used && new Map(lines(used))
          const now = lines(latest)
          const gone = said ? [...said].filter(([what]) => !now.some(([w]) => w === what)) : []
          return (
            <>
              <p>
                {used ? <><Badge text="In use" tone="good" /> Version {used.version}</> : <Badge text="Proposed" tone="warn" />}
                {used && proposed && <> <Badge text="Change proposed" tone="warn" /> Version {proposed.version}</>}
              </p>
              <h2>{proposed ? `What ${proposed.proposedBy} proposes` : 'What it is'}</h2>
              <TableBox label={`Version ${latest.version}`}>
                <table>
                  <thead>
                    <tr>
                      <th scope="col">Part</th>
                      <th scope="col">Version {latest.version}</th>
                      {said && <th scope="col">Version {used!.version}, in use</th>}
                    </tr>
                  </thead>
                  <tbody>
                    {now.map(([what, says], i) => (
                      <tr key={i} className={said && said.get(what) !== says ? 'selected' : undefined}>
                        <th scope="row" className="wraps">{what}</th>
                        <td className="wraps">{says}</td>
                        {said && <td>{said.get(what) === says ? 'The same' : said.get(what) ?? 'Not there'}</td>}
                      </tr>
                    ))}
                    {gone.map(([what, says]) => (
                      <tr key={what} className="selected">
                        <th scope="row" className="wraps">{what}</th>
                        <td>Not there any more</td>
                        <td>{says}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </TableBox>
              {mayChange ? <p><Link className="button" to="change">Propose a change</Link></p> : <p className="notice">{INSTRUMENTS_FIXED}</p>}
              {proposed && mayChange && <Confirm key={proposed.version} instrumentId={instrumentId} proposed={proposed} used={used} />}
              <h2>Versions</h2>
              <ul>
                {versions.map((v) => (
                  <li key={v.version}>
                    Version {v.version}: proposed {utc(v.proposedAt)} by {v.proposedBy}
                    {v.confirmedAt ? `, confirmed ${utc(v.confirmedAt)} by ${v.confirmedBy}. Evidence: ${v.evidence}` : ', not confirmed'}
                  </li>
                ))}
              </ul>
            </>
          )
        }}
      </Answer>
      <p><Link to={`/books/${book.id}/instruments`}>All instruments</Link></p>
    </>
  )
}

function Confirm({ instrumentId, proposed, used }: { instrumentId: string; proposed: InstrumentVersion; used?: InstrumentVersion }) {
  const book = useBook()
  const subject = useSubject()
  const client = useQueryClient()
  const [evidence, setEvidence] = useState('')
  const again = () => client.invalidateQueries({ queryKey: keys.book(subject, book.id) })
  const confirm = useMutation({
    mutationFn: () => api.confirmInstrument(book.id, instrumentId, proposed.version, evidence.trim()),
    onSuccess: again,
    onError: (e) => e instanceof ApiError && (e.status === 409 || e.status === 412) && void again(),
  })
  return (
    <section aria-labelledby="confirm">
      <h2 id="confirm">Confirm it</h2>
      {proposed.proposedBy.toLowerCase() === subject.toLowerCase() ? (
        <p>You proposed this, so somebody else has to confirm it.</p>
      ) : (
        <form onSubmit={(e) => { e.preventDefault(); confirm.mutate() }}>
          <label className="field">
            Evidence
            <textarea rows={3} maxLength={4000} value={evidence} aria-describedby="evidence-help" onChange={(e) => setEvidence(e.target.value)} />
          </label>
          <p id="evidence-help" className="quiet">Where you looked the names and dates up, such as a notice of the exchange.</p>
          <p>
            {used ? 'Files of open sessions that used the earlier version have to be read again. Finished imports and reports do not change.'
              : 'Files that wait for one of its names can be read again after that.'}
          </p>
          <button type="submit" className="primary" disabled={!evidence.trim() || confirm.isPending}>
            {confirm.isPending ? 'Confirming…' : `Confirm version ${proposed.version}`}
          </button>
          {confirm.isError && <Failure error={confirm.error} safe="Confirm it again. That does no harm." />}
        </form>
      )}
    </section>
  )
}
