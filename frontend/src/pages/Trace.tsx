import { Fragment, type ReactNode } from 'react'
import { Link, useParams } from 'react-router'
import type { Cash, CashStep, Instrument, Quote, Source, Stated } from '../api/client'
import { digits, money, signOf, words } from '../format'
import { Amount, Fact, TableBox } from '../ui'

/** Each row leads to what it holds. The run only has to be named outside its own pages. */
export function Sources({ sources, runId }: { sources: (Source | undefined)[]; runId?: string }) {
  return sources.map((s, i) => (
    <Fragment key={i}>
      {i > 0 && ', '}
      {s ? <Row file={s.file} row={s.row} runId={runId} /> : 'No row'}
    </Fragment>
  ))
}

function Row({ file, row, runId }: { file: string; row: number; runId?: string }) {
  const here = useParams()
  return (
    <Link to={`/books/${here.bookId}/runs/${runId ?? here.runId}/source?${new URLSearchParams({ file, row: String(row) })}`}>
      {file} row {row}
    </Link>
  )
}

/** Times are as the source wrote them, with its own offset. */
const time = (text: string) => text.replace('T', ' ')

const stated = (s: Stated) => (s.source ? <><Row file={s.file} row={s.source.row} />, from {s.producingSystem}</> : `No row in ${s.file}`)

/** Unfinished says that entries are missing from the middle, so nobody adds up what is shown. */
export function CashTrace({ cash, steps, unfinished }: { cash: Cash; steps: CashStep[]; unfinished: boolean }) {
  return cash.balances.map((b) => (
    <Balance key={b.currency} balance={b} steps={steps.filter((s) => s.currency === b.currency)} unfinished={unfinished} />
  ))
}

/** Each currency adds up on its own, so a break in one cannot hide behind another. */
function Balance({ balance: b, steps, unfinished }: { balance: Cash['balances'][number]; steps: CashStep[]; unfinished: boolean }) {
  const sign = signOf(b.currency)
  return (
    <TableBox label={`Cash in ${b.currency} from the opening book to the statement`}>
      <table>
        <caption>Every entry in {b.currency}, in the order applied.</caption>
        <thead>
          <tr>
            <th scope="col">Entry</th>
            <th scope="col" className="number">Effect</th>
            <th scope="col" className="number">Cash after</th>
            <th scope="col">Time</th>
            <th scope="col">Calculation</th>
            <th scope="col">Source</th>
          </tr>
        </thead>
        <tbody>
          <tr>
            <th scope="row">Opening cash</th>
            <td />
            <td className="number">{money(b.opening.amount, sign)}</td>
            <td />
            <td />
            <td>{stated(b.opening)}</td>
          </tr>
          {steps.map((s) => (
            <tr key={`${s.eventId} ${s.type}`}>
              <th scope="row">
                {words(s.type)} {s.eventId}
              </th>
              <td className="number">{money(s.effect, sign, true)}</td>
              <td className="number">{money(s.balance, sign)}</td>
              <td>{time(s.occurredAt)}</td>
              <td>
                {s.calculation}
                {s.instrumentId && ` (${s.instrumentId})`}
              </td>
              <td>
                <Sources sources={[s.source]} />
              </td>
            </tr>
          ))}
          {unfinished && (
            <tr>
              <td colSpan={6}>More entries come here. They are not shown yet.</td>
            </tr>
          )}
          <Compare
            expected={b.expected === undefined ? 'Not in the book' : money(b.expected, sign)}
            reported={b.reported.amount === undefined ? 'Not in the statement' : money(b.reported.amount, sign)}
            from={stated(b.reported)}
            difference={money(b.difference, sign, true)}
          />
        </tbody>
      </table>
    </TableBox>
  )
}

function Compare(p: { expected: string; reported: string; from: ReactNode; difference: string }) {
  return (
    <>
      <tr className="total">
        <th scope="row">Expected</th>
        <td />
        <td className="number">{p.expected}</td>
        <td colSpan={2} />
        <td>Calculated from the rows above</td>
      </tr>
      <tr>
        <th scope="row">Reported</th>
        <td />
        <td className="number">{p.reported}</td>
        <td colSpan={2} />
        <td>{p.from}</td>
      </tr>
      <tr className="total">
        <th scope="row">Expected less reported</th>
        <td />
        <td className="number">{p.difference}</td>
        <td colSpan={2} />
        <td />
      </tr>
    </>
  )
}

export function InstrumentTrace({ trace }: { trace: Instrument }) {
  return (
    <>
      <dl>
        <Fact name="Symbol and venue">
          {trace.symbol ?? '–'} {trace.venue}
        </Fact>
        <Fact name="Value">
          {trace.value && trace.currency && trace.currency !== 'GBP' && (
            <><Amount of={{ amount: trace.value, currency: trace.currency }} /> or </>
          )}
          {money(trace.valueGbp, '£')}
        </Fact>
        <Fact name="Share of the book">{trace.weightPct === undefined ? '–' : `${trace.weightPct}%`}</Fact>
        <Fact name="Contribution before currency">{money(trace.localPnlGbp, '£', true)}</Fact>
      </dl>
      <TableBox label="Units from the opening book to the statement">
        <table>
          <caption>Every fill, dividend, fee and tax, in the order applied.</caption>
          <thead>
            <tr>
              <th scope="col">Entry</th>
              <th scope="col" className="number">Units</th>
              <th scope="col" className="number">Units after</th>
              <th scope="col">Time</th>
              <th scope="col">Details</th>
              <th scope="col">Source</th>
            </tr>
          </thead>
          <tbody>
            <tr>
              <th scope="row">Opening units</th>
              <td />
              <td className="number">{trace.opening.amount ? digits(trace.opening.amount) : 'Not held'}</td>
              <td />
              <td />
              <td>{stated(trace.opening)}</td>
            </tr>
            {trace.steps.map((s) => (
              <tr key={s.eventId}>
                <th scope="row">
                  {words(s.type)} {s.eventId}
                </th>
                <td className="number">{s.units ? digits(s.units) : '–'}</td>
                <td className="number">{digits(s.unitsAfter)}</td>
                <td>{time(s.occurredAt)}</td>
                <td>
                  {s.price ? `At ${money(s.price, '$')}, fee ${money(s.fee, '$')}` : `Cash ${money(s.amount, '$', true)}`}
                </td>
                <td>
                  <Sources sources={[s.source]} />
                </td>
              </tr>
            ))}
            <Compare
              expected={trace.expected === undefined ? 'Not in the book' : digits(trace.expected)}
              reported={trace.reported.amount === undefined ? 'Not reported' : digits(trace.reported.amount)}
              from={stated(trace.reported)}
              difference={trace.difference === undefined ? '–' : digits(trace.difference)}
            />
          </tbody>
        </table>
      </TableBox>
      <TableBox label="Prices and rates used">
        <table>
          <thead>
            <tr>
              <th scope="col">Price or rate</th>
              <th scope="col" className="number">Value</th>
              <th scope="col">Observed</th>
              <th scope="col">Available</th>
              <th scope="col">Source</th>
            </tr>
          </thead>
          <tbody>
            <Price name="Opening price" quote={trace.openingPrice} value={quoted(trace.openingPrice)} />
            <Price name="Closing price" quote={trace.closingPrice} value={quoted(trace.closingPrice)} />
            {trace.rates.map((r) => (
              <Price
                key={`${r.session} ${r.currency}`}
                name={`${r.currency} per EUR, ${r.session}`}
                quote={r}
                value={digits(r.perEuro)}
              />
            ))}
          </tbody>
        </table>
      </TableBox>
    </>
  )
}

/** A price in pence is shown as the source wrote it and as the money that Atlas calculates with. */
function quoted(q: Quote | undefined): ReactNode {
  if (!q) return 'No price'
  const price = <Amount of={{ amount: q.scaledPrice, currency: q.currency }} />
  return q.unit === q.currency ? price : <>{digits(q.price)} {q.unit}, which is {price}</>
}

type Observed = Pick<Quote, 'observedAt' | 'availableAt' | 'sourceId' | 'source'>

function Price({ name, quote, value }: { name: string; quote?: Observed; value: ReactNode }) {
  return (
    <tr>
      <th scope="row">{name}</th>
      <td className="number">{value}</td>
      <td>{quote ? time(quote.observedAt) : '–'}</td>
      <td>{quote ? time(quote.availableAt) : '–'}</td>
      <td>{quote ? <><Row file={quote.source.file} row={quote.source.row} />, {quote.sourceId}</> : '–'}</td>
    </tr>
  )
}
