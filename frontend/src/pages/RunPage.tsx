import { useQuery } from '@tanstack/react-query'
import { Link, useSearchParams } from 'react-router'
import { api, type Bridge, type Driver, type RunDetail } from '../api/client'
import { isNegative, money, signOf, words } from '../format'
import { Amount, Answer, Fact, Loading, PageTitle, TableBox } from '../ui'
import { CheckFacts } from './Checks'
import { useRun } from './RunLayout'
import { Sources } from './Trace'
import { More, usePages } from './usePages'

const CHECKS: Record<string, string> = {
  VERIFIED: 'Agrees',
  BREAK: 'Differs',
  UNVERIFIED: 'Not checked, nothing to compare with',
}

export function RunPage() {
  const { book, run, scope } = useRun()
  const bridge = useQuery({
    queryKey: [...scope, 'bridge'],
    queryFn: ({ signal }) => api.bridge(book.id, run.id, signal),
    staleTime: Infinity, // A finished run never changes.
  })
  return (
    <>
      <PageTitle>Value and P&amp;L</PageTitle>
      <dl className="stats">
        <Fact name="Opening value">{money(run.openingValue, '£')}</Fact>
        <Fact name="Net flows">{money(run.netFlow, '£', true)}</Fact>
        <Fact name="Economic P&L">{money(run.pnl, '£', true)}</Fact>
        <Fact name="Closing value">{money(run.closingValue, '£')}</Fact>
      </dl>
      <p className="quiet">Net flows are money moved in or out. They are not profit.</p>
      <Answer query={bridge} what="the drivers">
        {(b) => <Drivers bridge={b} rateGap={run.rateGap} />}
      </Answer>
      {run.currencies && <CurrencyEffects of={run.currencies.effects} />}
      {run.currencies && <CashBalances of={run.currencies.cash} />}
      <section aria-labelledby="quality">
        <h2 id="quality">Checks on the data</h2>
        <dl>
          <Fact name="Exceptions">
            {run.exceptions.length === 0 ? 'None' : <Link to="breaks">{run.exceptions.length} to look at</Link>}
          </Fact>
          <CheckFacts run={run} />
          <Fact name="Opening book against the previous close">{CHECKS[bridge.data?.openingBook ?? ''] ?? '–'}</Fact>
          <Fact name="Previous session">
            {run.openedFrom ? (
              <Link to={`/books/${book.id}/runs/${run.openedFrom}`}>
                Closed {run.openingDate}
              </Link>
            ) : (
              'Not in Atlas'
            )}
          </Fact>
        </dl>
      </section>
    </>
  )
}

function CurrencyEffects({ of }: { of: NonNullable<RunDetail['currencies']>['effects'] }) {
  if (of.length === 0) return null
  return (
    <section aria-labelledby="currencies">
      <h2 id="currencies">Effect of each currency</h2>
      <TableBox label="Value and effect by currency">
        <table>
          <thead>
            <tr>
              <th scope="col">Currency</th>
              <th scope="col" className="number">Value at the opening</th>
              <th scope="col" className="number">Effect of the exchange rate</th>
            </tr>
          </thead>
          <tbody>
            {of.map((e) => (
              <tr key={e.opening.currency}>
                <th scope="row">{e.opening.currency}</th>
                <td className="number"><Amount of={e.opening} /></td>
                <td className="number"><Amount of={e.effect} signed /></td>
              </tr>
            ))}
          </tbody>
        </table>
      </TableBox>
    </section>
  )
}

/** What the book should hold. Whether the statement agrees is an exception of its own. */
function CashBalances({ of }: { of: NonNullable<RunDetail['currencies']>['cash'] }) {
  if (of.length === 0) return null
  return (
    <section aria-labelledby="cash">
      <h2 id="cash">Cash by currency</h2>
      <TableBox label="Cash at the opening and the close">
        <table>
          <thead>
            <tr>
              <th scope="col">Currency</th>
              <th scope="col" className="number">At the opening</th>
              <th scope="col" className="number">At the close</th>
              <th scope="col" className="number">Overdraft allowed</th>
            </tr>
          </thead>
          <tbody>
            {of.map((c) => (
              <tr key={c.currency}>
                <th scope="row">{c.currency}</th>
                <td className="number">{c.opening === undefined ? 'None' : money(c.opening, signOf(c.currency))}</td>
                <td className="number">{money(c.expected, signOf(c.currency))}</td>
                <td className="number">{c.overdraft === undefined ? 'None' : money(c.overdraft, signOf(c.currency))}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </TableBox>
    </section>
  )
}

const lower = (text: string) => text.charAt(0).toLowerCase() + text.slice(1)

function Drivers({ bridge, rateGap }: { bridge: Bridge; rateGap: RunDetail['rateGap'] }) {
  const [params, setParams] = useSearchParams()
  const selected = params.get('driver')
  const known = selected === 'FLOWS' || bridge.drivers.some((d) => d.name === selected)
  const select = (name: string) => setParams(name === selected ? {} : { driver: name }, { replace: true })
  const row = (name: string, label: string, usd: string | undefined, gbp: string, without = 'None') => (
    <tr key={name} className={name === selected ? 'selected' : undefined}>
      <th scope="row">
        <button type="button" className="plain-button" aria-expanded={name === selected} onClick={() => select(name)}>
          {label}
        </button>
      </th>
      <td className="number">{usd === undefined ? without : money(usd, '$', true)}</td>
      <td className="number">{money(gbp, '£', true)}</td>
    </tr>
  )
  return (
    <section aria-labelledby="drivers">
      <h2 id="drivers">What moved the value</h2>
      <Bars drivers={bridge.drivers} />
      <TableBox label="Drivers of the P&L">
        <table>
          <caption>Select a driver to see the source rows behind it.</caption>
          <thead>
            <tr>
              <th scope="col">Driver</th>
              <th scope="col" className="number">In USD</th>
              <th scope="col" className="number">In GBP at the closing rate</th>
            </tr>
          </thead>
          <tbody>
            {bridge.drivers.map((d) => row(d.name, words(d.name), d.usd, d.gbp, d.name === 'CURRENCY' ? 'None' : 'Several currencies'))}
            <tr>
              <th scope="row">Display rounding</th>
              <td />
              <td className="number">{money(bridge.roundingGbp, '£', true)}</td>
            </tr>
            <tr className="total">
              <th scope="row">Economic P&amp;L</th>
              <td />
              <td className="number">{money(bridge.pnlGbp, '£', true)}</td>
            </tr>
            {row('FLOWS', 'Net flows, not part of the P&L', bridge.netFlowUsd, bridge.netFlowGbp)}
          </tbody>
        </table>
      </TableBox>
      <p className="quiet">
        Arithmetic check: the lines add up to the P&amp;L with {money(bridge.residualGbp, '£', true)} left over. This tests
        the calculation and not the data it was given. Each line is rounded only for display.
      </p>
      {rateGap && (
        <p className="quiet">
          Prices are from the close. The exchange rates were fixed {lower(rateGap.closingText)}
          {rateGap.openingText !== rateGap.closingText && `, and ${lower(rateGap.openingText)} in the opening session`}.
          Currency moves in between are not in the value.
        </p>
      )}
      {selected && known && <Lines key={selected} driver={selected} />}
    </section>
  )
}

/** Lengths are for the eye only. Every amount is written beside its bar, and the table says the same. */
function Bars({ drivers }: { drivers: Driver[] }) {
  const largest = Math.max(...drivers.map((d) => Math.abs(Number(d.gbp))), 0.01)
  return (
    <figure className="bars">
      <figcaption>Contribution to the P&amp;L in GBP. Losses go left, gains go right.</figcaption>
      {drivers.map((d) => {
        const down = isNegative(d.gbp)
        const text = `${words(d.name)} ${money(d.gbp, '£', true)}`
        return (
          <div key={d.name} className="bar-row" title={text}>
            <span>{words(d.name)}</span>
            <span className="bar-track" aria-hidden="true">
              <span className={down ? 'bar down' : 'bar up'} style={{ width: `${(Math.abs(Number(d.gbp)) / largest) * 50}%` }} />
            </span>
            <span className="number">{money(d.gbp, '£', true)}</span>
          </div>
        )
      })}
    </figure>
  )
}

function Lines({ driver }: { driver: string }) {
  const { book, run, scope } = useRun()
  const title = driver === 'FLOWS' ? 'Net flows' : words(driver)
  const { rows, more } = usePages([...scope, 'lines', driver], (cursor, signal) =>
    api.lines(book.id, run.id, driver, cursor, signal),
  )
  return (
    <section aria-labelledby="lines" aria-live="polite">
      <h3 id="lines">{title}: source rows</h3>
      {!rows ? (
        !more.error && <Loading what="the rows" />
      ) : rows.length === 0 ? (
        <p>No row of any file contributed to this.</p>
      ) : (
        <TableBox label={`Rows behind ${title.toLowerCase()}`}>
          <table>
            <caption>Largest first, whether a gain or a loss.</caption>
            <thead>
              <tr>
                <th scope="col">Entry</th>
                <th scope="col">Calculation</th>
                <th scope="col" className="number">In its currency</th>
                <th scope="col" className="number">In GBP</th>
                <th scope="col">Source</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((l) => (
                <tr key={l.label}>
                  <th scope="row">{l.label}</th>
                  <td>{l.calculation}</td>
                  <td className="number">{l.local === undefined ? 'None' : <Amount of={{ amount: l.local, currency: l.currency }} signed />}</td>
                  <td className="number">{money(l.gbp, '£', true)}</td>
                  <td>
                    <Sources sources={l.sources} />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </TableBox>
      )}
      <More more={more} what="rows" />
    </section>
  )
}
