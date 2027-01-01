import { useQuery } from '@tanstack/react-query'
import { Link, useSearchParams } from 'react-router'
import { api, type RateDay, type Rates } from '../api/client'
import { useBook } from '../App'
import { utc, type Tone } from '../format'
import { keys, useSubject } from '../session'
import { Answer, Badge, PageTitle, TableBox } from '../ui'

/** A day without a rate always says why, so that nobody takes a holiday for a fault or a fault for a holiday. */
const GAPS: Record<Exclude<RateDay['state'], 'PUBLISHED'>, { text: string; tone: Tone }> = {
  CLOSED: { text: 'Closed, no rate', tone: 'plain' },
  MISSING: { text: 'Missing', tone: 'bad' },
  NOT_DUE: { text: 'Not published yet', tone: 'plain' },
  NOT_COLLECTED: { text: 'Not collected', tone: 'plain' },
}

/** The reference rates of the European Central Bank, a month at a time. */
export function RatesPage() {
  const book = useBook()
  const subject = useSubject()
  const [params] = useSearchParams()
  const to = params.get('to') ?? undefined
  const rates = useQuery({
    queryKey: [...keys.book(subject, book.id), 'rates', to],
    queryFn: ({ signal }) => api.rates(book.id, to, signal),
  })
  return (
    <>
      <PageTitle>Exchange rates</PageTitle>
      <p>
        Euro reference rates. Source: European Central Bank, which publishes them for information on working days around
        16:00 in Frankfurt. Reports do not use these rates yet. They use the ones in their own files.
      </p>
      <Answer query={rates} what="the exchange rates">{(data) => <Month data={data} latest={to === undefined} />}</Answer>
    </>
  )
}

function Month({ data, latest }: { data: Rates; latest: boolean }) {
  return (
    <>
      {data.firstDay === undefined && (
        <p className="notice">
          Atlas is not downloading rates for this organisation. An administrator can turn it on.
        </p>
      )}
      {data.firstDay !== undefined && data.lastDownload?.error && data.lastDownload.state !== 'SUCCEEDED' && (
        <p className="notice bad">
          <strong>The latest download did not work.</strong> {data.lastDownload.error}. Atlas asks again by itself.
        </p>
      )}
      <TableBox label={`Exchange rates from ${data.from} to ${data.to}`}>
        <table>
          <thead>
            <tr>
              <th scope="col">Day</th>
              {data.currencies.map((c) => <th key={c} scope="col" className="number">{c} for 1 EUR</th>)}
              <th scope="col">State</th>
            </tr>
          </thead>
          <tbody>
            {data.days.map((d) => (
              <tr key={d.day}>
                <th scope="row">{d.day}</th>
                {data.currencies.map((c) => <Rate key={c} day={d} currency={c} />)}
                <td><State day={d} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      </TableBox>
      <nav aria-label="Months">
        <Link to={`?to=${before(data.from)}`}>Earlier</Link>
        {!latest && <Link to="?">Latest</Link>}
      </nav>
    </>
  )
}

function Rate({ day, currency }: { day: RateDay; currency: string }) {
  const rate = day.rates.find((r) => r.currency === currency)
  return <td className="number">{rate?.current.rate ?? '–'}</td>
}

function State({ day }: { day: RateDay }) {
  if (day.state !== 'PUBLISHED') return <Badge {...GAPS[day.state]} />
  const changed = day.rates.some((r) => r.replaced.length > 0)
  const received = day.rates.map((r) => r.replaced[0] ?? r.current).map((r) => r.recordedAt).sort().at(-1) ?? ''
  return (
    <>
      {changed && <Badge text="Changed" tone="warn" />}Received {utc(received)}
      {day.rates.flatMap((rate) => rate.replaced.map((r, n) => (
        <div key={`${rate.currency} ${r.version}`} className="quiet">
          {rate.currency} was {r.rate} until {utc((rate.replaced[n + 1] ?? rate.current).recordedAt)}
        </div>
      )))}
    </>
  )
}

/** The day before, as the calendar has it and without any time zone. */
function before(day: string): string {
  return new Date(Date.parse(`${day}T00:00:00Z`) - 86_400_000).toISOString().slice(0, 10)
}
