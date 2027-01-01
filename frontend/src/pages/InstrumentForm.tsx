import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useId, useState } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router'
import { api, type InstrumentBody, type Instruments, type InstrumentVersion } from '../api/client'
import { useBook } from '../App'
import { SCHEMES, type Scheme } from '../mapping'
import { keys, useSubject } from '../session'
import { Answer, Failure, PageTitle } from '../ui'
import { useInstrument } from './InstrumentPage'
import { INSTRUMENTS_FIXED, nameText, useInstruments } from './InstrumentsPage'

interface Listing { venue: string; currency: string; priceUnit: string; primary: boolean }
interface Name { scheme: Scheme; value: string; venue: string; source: string; validFrom: string; validTo: string }
interface Draft { instrumentId: string; name: string; assetClass: string; issuer: string; country: string; listings: Listing[]; names: Name[] }

const LISTING: Listing = { venue: '', currency: 'USD', priceUnit: 'USD', primary: false }
const NAME: Name = { scheme: 'ISIN', value: '', venue: '', source: '', validFrom: '', validTo: '' }

const draftOf = (instrumentId: string, v: InstrumentVersion): Draft => ({
  instrumentId, name: v.name, assetClass: v.assetClass, issuer: v.issuer, country: v.country ?? '', listings: v.listings,
  names: v.identifiers.map((i) => ({ ...i, venue: i.venue ?? '', source: i.source ?? '', validTo: i.validTo ?? '' })),
})

/** Proposes an instrument or a change. It may start with a name that a file had. */
export function InstrumentForm() {
  const { instrumentId } = useParams()
  const [params] = useSearchParams()
  const all = useInstruments()
  const before = useInstrument(instrumentId ?? '', instrumentId !== undefined)
  const scheme = params.get('scheme') as Scheme | null
  const name = scheme && scheme in SCHEMES
    ? { ...NAME, scheme, value: params.get('value') ?? '', venue: params.get('venue') ?? '', source: params.get('source') ?? '' } : undefined
  return (
    <>
      <PageTitle>{instrumentId ? `Change ${instrumentId}` : 'Propose an instrument'}</PageTitle>
      <Answer query={all} what="the instruments">
        {(data) => !data.mayChange ? <p>{INSTRUMENTS_FIXED}</p>
          : !instrumentId ? (
            <>
              {name && <Known data={data} name={name} />}
              <Form all={data} replaces={0} start={{ instrumentId: '', name: '', assetClass: '', issuer: '', country: '',
                listings: [{ ...LISTING, venue: name?.venue ?? '', primary: true }], names: [name ?? NAME] }} />
            </>
          ) : (
            <Answer query={before} what="this instrument">
              {({ versions }) => {
                const start = draftOf(instrumentId, versions[0]!)
                return <Form all={data} replaces={versions[0]!.version} start={name ? { ...start, names: [...start.names, name] } : start} />
              }}
            </Answer>
          )}
      </Answer>
    </>
  )
}

/** The usual case: Atlas knows the share and not this name. */
function Known({ data, name }: { data: Instruments; name: Name }) {
  const [params] = useSearchParams()
  const [chosen, setChosen] = useState('')
  const list = useId()
  const known = data.items.find((i) => i.instrumentId === chosen)
  return (
    <section aria-labelledby="known" className="notice">
      <h2 id="known">{nameText(name)}</h2>
      <p>A file has this name for {params.get('day')}. If Atlas knows the share under another name, add this one to it.</p>
      <label className="field">
        Instrument that Atlas knows
        <input list={list} value={chosen} onChange={(e) => setChosen(e.target.value)} />
      </label>
      <datalist id={list}>{data.items.map((i) => <option key={i.instrumentId} value={i.instrumentId}>{(i.current ?? i.proposed)!.name}</option>)}</datalist>
      {known ? <Link className="button" to={`../instruments/${known.instrumentId}/change?${params}`}>Add it to {(known.current ?? known.proposed)!.name}</Link>
        : chosen && <p role="status">There is no instrument with this ID.</p>}
    </section>
  )
}

function Form({ all, start, replaces }: { all: Instruments; start: Draft; replaces: number }) {
  const book = useBook()
  const subject = useSubject()
  const client = useQueryClient()
  const navigate = useNavigate()
  const sources = useId()
  const [d, setDraft] = useState(start)
  const set = (part: Partial<Draft>) => setDraft({ ...d, ...part })
  const listing = (at: number, part: Partial<Listing>) => set({ listings: d.listings.map((l, i) => (i === at ? { ...l, ...part } : l)) })
  const name = (at: number, part: Partial<Name>) => set({ names: d.names.map((n, i) => (i === at ? { ...n, ...part } : n)) })
  const propose = useMutation({
    mutationFn: (body: InstrumentBody) => api.proposeInstrument(book.id, body),
    onSuccess: async () => {
      await client.invalidateQueries({ queryKey: keys.book(subject, book.id) })
      void navigate(`/books/${book.id}/instruments/${d.instrumentId.trim()}`)
    },
  })
  return (
    <form onSubmit={(e) => {
      e.preventDefault()
      propose.mutate({
        instrumentId: d.instrumentId.trim(), name: d.name.trim(), assetClass: d.assetClass, issuer: d.issuer.trim(),
        country: d.country || undefined, listings: d.listings, replaces: replaces || undefined,
        identifiers: d.names.map((n) => ({
          scheme: n.scheme, value: n.value.trim(), venue: n.scheme === 'ISIN' ? undefined : n.venue || undefined,
          source: n.scheme === 'SOURCE_CODE' ? n.source : undefined, validFrom: n.validFrom, validTo: n.validTo || undefined,
        })),
      })
    }}>
      <h2>What it is</h2>
      <div className="statement">
        <label className="field">
          ID in Atlas
          <input required maxLength={40} value={d.instrumentId} readOnly={replaces > 0} aria-describedby="id-help" onChange={(e) => set({ instrumentId: e.target.value })} />
        </label>
        <label className="field">Name<input required maxLength={200} value={d.name} onChange={(e) => set({ name: e.target.value })} /></label>
        <label className="field">
          Kind
          <select required value={d.assetClass} onChange={(e) => set({ assetClass: e.target.value })}>
            <option value="">Choose</option>
            <option value="EQUITY">Share</option>
            <option value="ETF">Exchange-traded fund</option>
          </select>
        </label>
        <label className="field">Issuer<input required maxLength={200} value={d.issuer} onChange={(e) => set({ issuer: e.target.value })} /></label>
        <label className="field">
          Country, two letters, if known
          <input maxLength={2} value={d.country} onChange={(e) => set({ country: e.target.value.toUpperCase() })} />
        </label>
      </div>
      <p id="id-help" className="quiet">
        Files with the columns of Atlas use this ID, and it never changes. If such files exist already, take the one they have.
      </p>

      <h2>Where it trades</h2>
      {d.listings.map((l, i) => (
        <fieldset key={i} className="entry">
          <legend>Listing {i + 1}</legend>
          <div className="statement">
            <label className="field">
              Listing {i + 1}: market code, such as XNAS
              <input required maxLength={4} value={l.venue} onChange={(e) => listing(i, { venue: e.target.value.toUpperCase() })} />
            </label>
            <label className="field">
              Listing {i + 1}: currency
              <input required maxLength={3} value={l.currency}
                onChange={(e) => listing(i, { currency: e.target.value.toUpperCase(), priceUnit: e.target.value.toUpperCase() })} />
            </label>
            {l.currency === 'GBP' && (
              <label className="field">
                Listing {i + 1}: prices in
                <select value={l.priceUnit} onChange={(e) => listing(i, { priceUnit: e.target.value })}>
                  <option value="GBP">Pounds</option>
                  <option value="GBX">Pence</option>
                </select>
              </label>
            )}
            <label className="check">
              <input type="radio" name="primary" checked={l.primary}
                onChange={() => set({ listings: d.listings.map((x, at) => ({ ...x, primary: at === i })) })} />
              Prices are taken from listing {i + 1}
            </label>
          </div>
          {d.listings.length > 1 && !l.primary && <button type="button" onClick={() => set({ listings: d.listings.filter((_, at) => at !== i) })}>Remove listing {i + 1}</button>}
        </fieldset>
      ))}
      <button type="button" disabled={d.listings.length >= 20} onClick={() => set({ listings: [...d.listings, LISTING] })}>Add a listing</button>

      <h2>What it is called</h2>
      <p>
        A name counts from its first to its last day, both included. After a change of ticker, end the old one and add the
        new one.
      </p>
      <datalist id={sources}>{all.sources.map((s) => <option key={s} value={s} />)}</datalist>
      {d.names.map((n, i) => (
        <fieldset key={i} className="entry">
          <legend>Identifier {i + 1}</legend>
          <div className="statement">
            <label className="field">
              Identifier {i + 1}: kind
              <select value={n.scheme} onChange={(e) => name(i, { scheme: e.target.value as Scheme })}>
                {Object.entries(SCHEMES).map(([s, text]) => <option key={s} value={s}>{text}</option>)}
              </select>
            </label>
            <label className="field">
              Identifier {i + 1}: value
              <input required maxLength={200} value={n.value} onChange={(e) => name(i, { value: e.target.value })} />
            </label>
            {n.scheme !== 'ISIN' && (
              <label className="field">
                Identifier {i + 1}: exchange
                <select required={n.scheme === 'TICKER'} value={n.venue} onChange={(e) => name(i, { venue: e.target.value })}>
                  <option value="">{n.scheme === 'TICKER' ? 'Choose' : 'For all'}</option>
                  {[...new Set([...d.listings.map((l) => l.venue), n.venue])].filter(Boolean).map((v) => <option key={v}>{v}</option>)}
                </select>
              </label>
            )}
            {n.scheme === 'SOURCE_CODE' && (
              <label className="field">
                Identifier {i + 1}: source
                <input required list={sources} maxLength={200} value={n.source} onChange={(e) => name(i, { source: e.target.value })} />
              </label>
            )}
            <label className="field">
              Identifier {i + 1}: first day
              <input required type="date" value={n.validFrom} onChange={(e) => name(i, { validFrom: e.target.value })} />
            </label>
            <label className="field">
              Identifier {i + 1}: last day, if it ended
              <input type="date" value={n.validTo} onChange={(e) => name(i, { validTo: e.target.value })} />
            </label>
          </div>
          {d.names.length > 1 && <button type="button" onClick={() => set({ names: d.names.filter((_, at) => at !== i) })}>Remove identifier {i + 1}</button>}
        </fieldset>
      ))}
      <button type="button" disabled={d.names.length >= 100} onClick={() => set({ names: [...d.names, NAME] })}>Add an identifier</button>

      <p className="quiet">Nobody uses it until another person confirms it.</p>
      <button type="submit" className="primary" disabled={propose.isPending}>{propose.isPending ? 'Proposing…' : 'Propose it'}</button>
      {propose.isError && <Failure error={propose.error} safe="Propose it again. That does no harm." />}
    </form>
  )
}
