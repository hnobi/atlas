import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useRef, useState } from 'react'
import { useSearchParams } from 'react-router'
import { api, type Risk, type Scenario } from '../api/client'
import { digits, money, sameNumber, toFraction, toPercent, utc } from '../format'
import { Answer, Failure, PageTitle, TableBox } from '../ui'
import { useRun } from './RunLayout'

export function RiskPage() {
  const { book, run, scope } = useRun()
  const [params] = useSearchParams()
  const scenarioId = params.get('scenario') ?? ''
  const risk = useQuery({
    queryKey: [...scope, 'risk'],
    queryFn: ({ signal }) => api.risk(book.id, run.id, signal),
    staleTime: Infinity,
  })
  const scenario = useQuery({
    queryKey: [...scope, 'scenario', scenarioId],
    queryFn: ({ signal }) => api.scenario(book.id, run.id, scenarioId, signal),
    enabled: scenarioId !== '',
    staleTime: Infinity,
  })
  return (
    <>
      <PageTitle>Risk</PageTitle>
      <Answer query={risk} what="risk">
        {(r) => (
          <>
            <Limit risk={r} />
            <section aria-labelledby="official">
              <h2 id="official">Stress in the mandate</h2>
              <p>
                Equity prices {signed(r.equityShock)}% and the value of USD in GBP {signed(r.usdInGbpShock)}%. This is
                part of the official result.
              </p>
              <Effects label="Stress in the mandate, in GBP" of={r} />
            </section>
            <section aria-labelledby="what-if">
              <h2 id="what-if">Try other shocks</h2>
              <p>A what-if on this run. It is kept beside the run and never changes the official result.</p>
              {scenarioId && !scenario.data ? (
                <Answer query={scenario} what="the scenario">
                  {() => null}
                </Answer>
              ) : (
                <WhatIf risk={r} scenario={scenario.data} />
              )}
            </section>
          </>
        )}
      </Answer>
    </>
  )
}

const signed = (fraction: string) => {
  const text = digits(toPercent(fraction))
  return text.startsWith('−') || text === '0' ? text : `+${text}`
}

function Limit({ risk }: { risk: Risk }) {
  return (
    <section aria-labelledby="limit">
      <h2 id="limit">Single-name limit</h2>
      <p>No holding may be more than {toPercent(risk.maxWeight)}% of the closing book value, cash included.</p>
      {risk.breaches.length === 0 ? (
        <p>Every holding is within the limit.</p>
      ) : (
        <TableBox label="Holdings above the limit">
          <table>
            <caption>Percentages are not rounded. A reviewer must acknowledge each breach.</caption>
            <thead>
              <tr>
                <th scope="col">Instrument</th>
                <th scope="col" className="number">Excess in basis points</th>
                <th scope="col" className="number">Actual share, %</th>
                <th scope="col" className="number">Excess, percentage points</th>
              </tr>
            </thead>
            <tbody>
              {risk.breaches.map((b) => (
                <tr key={b.instrumentId}>
                  <th scope="row">{b.instrumentId}</th>
                  <td className="number">{b.excessBps}</td>
                  <td className="number">{toPercent(b.actual)}</td>
                  <td className="number">{toPercent(b.excess)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </TableBox>
      )}
    </section>
  )
}

function Effects({ label, of }: {
  label: string
  of: Pick<Risk, 'baselineGbp' | 'equityEffectGbp' | 'currencyEffectGbp' | 'stressedGbp' | 'changeGbp'>
}) {
  return (
    <TableBox label={label}>
      <table>
        <tbody>
          <tr>
            <th scope="row">Closing value</th>
            <td className="number">{money(of.baselineGbp, '£')}</td>
          </tr>
          <tr>
            <th scope="row">Equity prices</th>
            <td className="number">{money(of.equityEffectGbp, '£', true)}</td>
          </tr>
          <tr>
            <th scope="row">Currency, on the shocked book</th>
            <td className="number">{money(of.currencyEffectGbp, '£', true)}</td>
          </tr>
          <tr className="total">
            <th scope="row">Stressed value</th>
            <td className="number">{money(of.stressedGbp, '£')}</td>
          </tr>
          <tr className="total">
            <th scope="row">Change</th>
            <td className="number">{money(of.changeGbp, '£', true)}</td>
          </tr>
        </tbody>
      </table>
    </TableBox>
  )
}

function WhatIf({ risk, scenario }: { risk: Risk; scenario?: Scenario }) {
  const { book, run, scope } = useRun()
  const client = useQueryClient()
  const [, setParams] = useSearchParams()
  const [equity, setEquity] = useState(toPercent(scenario?.equityShock ?? risk.equityShock))
  const [usd, setUsd] = useState(toPercent(scenario?.usdInGbpShock ?? risk.usdInGbpShock))
  const equityShock = toFraction(equity)
  const usdInGbpShock = toFraction(usd)
  const request = useRef({ text: '', key: '' })
  const create = useMutation({
    mutationFn: (body: { equityShock: string; usdInGbpShock: string }) => {
      const text = JSON.stringify(body)
      // The same shocks after silence repeat the same request.
      if (request.current.text !== text) request.current = { text, key: crypto.randomUUID() }
      return api.createScenario(book.id, run.id, request.current.key, body)
    },
    onSuccess: (made) => {
      client.setQueryData([...scope, 'scenario', made.id], made)
      setParams({ scenario: made.id }, { replace: true })
    },
  })
  const stale =
    scenario !== undefined &&
    !(
      equityShock !== undefined && sameNumber(equityShock, scenario.equityShock) &&
      usdInGbpShock !== undefined && sameNumber(usdInGbpShock, scenario.usdInGbpShock)
    )
  if (!book.roles.includes('ANALYST')) {
    return (
      <>
        <p>Trying shocks needs the Analyst role.</p>
        {scenario && <Result scenario={scenario} stale={false} />}
      </>
    )
  }
  return (
    <>
      <form
        className="filters"
        aria-label="Shocks"
        onSubmit={(e) => {
          e.preventDefault()
          if (equityShock !== undefined && usdInGbpShock !== undefined) create.mutate({ equityShock, usdInGbpShock })
        }}
      >
        <Shock label="Equity prices" value={equity} valid={equityShock !== undefined} onChange={setEquity} />
        <Shock label="Value of USD in GBP" value={usd} valid={usdInGbpShock !== undefined} onChange={setUsd} />
        <button
          type="submit"
          className="primary"
          disabled={create.isPending || equityShock === undefined || usdInGbpShock === undefined}
        >
          {create.isPending ? 'Calculating…' : 'Calculate'}
        </button>
        <button
          type="button"
          onClick={() => {
            setEquity(toPercent(risk.equityShock))
            setUsd(toPercent(risk.usdInGbpShock))
          }}
        >
          Reset to the mandate
        </button>
      </form>
      {create.isError && <Failure error={create.error} safe="Calculating the same shocks again is safe." />}
      <div role="status">{scenario && <Result scenario={scenario} stale={stale} />}</div>
    </>
  )
}

function Shock(p: { label: string; value: string; valid: boolean; onChange: (value: string) => void }) {
  return (
    <label>
      {p.label}, change in %
      <input
        inputMode="text"
        value={p.value}
        aria-invalid={!p.valid}
        onChange={(e) => p.onChange(e.target.value)}
      />
      {!p.valid && <span className="error">Enter a number such as -20</span>}
    </label>
  )
}

function Result({ scenario: s, stale }: { scenario: Scenario; stale: boolean }) {
  return (
    <div className={stale ? 'stale' : undefined}>
      <h3>
        Hypothetical: equity prices {signed(s.equityShock)}%, USD in GBP {signed(s.usdInGbpShock)}%
      </h3>
      {stale && <p className="notice warn">The shocks above have changed since. Calculate again to update this.</p>}
      {s.provisional && <p>The run is blocked, so this rests on provisional figures.</p>}
      <Effects label="Hypothetical result, in GBP" of={s} />
      <p className="quiet">
        Scenario {s.id} on run {s.runId}, by {s.createdBy} at {utc(s.createdAt)}, model {s.modelVersion}. It says
        nothing about how likely the shocks are.
      </p>
    </div>
  )
}
