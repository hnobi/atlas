import { useInfiniteQuery, useQuery } from '@tanstack/react-query'
import { useLayoutEffect, useRef } from 'react'
import { useSearchParams } from 'react-router'
import { api, type Holding, type HoldingOrder } from '../api/client'
import { digits, money } from '../format'
import { Answer, Badge, Failure, Loading, PageTitle, TableBox } from '../ui'
import { useRun } from './RunLayout'
import { InstrumentTrace } from './Trace'

const COLUMNS: { sort: HoldingOrder['sort']; label: string }[] = [
  { sort: 'instrument', label: 'Instrument' },
  { sort: 'units', label: 'Units' },
  { sort: 'value', label: 'Value in USD' },
  { sort: 'contribution', label: 'Contribution in GBP' },
]

export function orderFrom(params: URLSearchParams): HoldingOrder {
  const sort = COLUMNS.find((c) => c.sort === params.get('sort'))?.sort ?? 'value'
  return { sort, descending: params.get('asc') !== '1' }
}

export function HoldingsPage() {
  const { book, run, scope } = useRun()
  const [params, setParams] = useSearchParams()
  const order = orderFrom(params)
  const holdings = useInfiniteQuery({
    queryKey: [...scope, 'holdings', order],
    queryFn: ({ pageParam, signal }) => api.holdings(book.id, run.id, order, pageParam, signal),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor,
    staleTime: Infinity,
  })
  const change = (values: Record<string, string>) => {
    const next = new URLSearchParams(params)
    Object.entries(values).forEach(([name, value]) => (value ? next.set(name, value) : next.delete(name)))
    setParams(next, { replace: true })
  }
  const opened = params.get('instrument')
  const rows = holdings.data?.pages.flatMap((p) => p.items)
  return (
    <>
      <PageTitle>Holdings</PageTitle>
      {holdings.isError && <Failure error={holdings.error} onRetry={() => void holdings.refetch()} />}
      {rows?.length === 0 ? (
        <p>This book holds only cash. No positions are missing.</p>
      ) : (
        // The header stays while another order loads, so the keyboard keeps its place.
        <TableBox label="List of holdings">
          <table>
            <caption>Select an instrument to see its fills and prices.</caption>
            <thead>
              <tr>
                {COLUMNS.map((c) => {
                  const active = c.sort === order.sort
                  return (
                    <th
                      key={c.sort}
                      scope="col"
                      className={c.sort === 'instrument' ? undefined : 'number'}
                      aria-sort={active ? (order.descending ? 'descending' : 'ascending') : undefined}
                    >
                      <button
                        type="button"
                        className="plain-button"
                        onClick={() => change({ sort: c.sort, asc: active && order.descending ? '1' : '' })}
                      >
                        {c.label}
                        <span aria-hidden="true">{active ? (order.descending ? ' ↓' : ' ↑') : ''}</span>
                      </button>
                    </th>
                  )
                })}
                <th scope="col" className="number">Price in USD</th>
                <th scope="col" className="number">Value in GBP</th>
                <th scope="col" className="number">Share of the book</th>
              </tr>
            </thead>
            <tbody>
              {rows?.map((h) => (
                <Row key={h.instrumentId} holding={h} onOpen={() => change({ instrument: h.instrumentId })} />
              )) ?? (
                <tr>
                  <td colSpan={7}>
                    <Loading what="holdings" />
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </TableBox>
      )}
      {holdings.hasNextPage && (
        <button type="button" onClick={() => void holdings.fetchNextPage()} disabled={holdings.isFetchingNextPage}>
          Show more holdings
        </button>
      )}
      <p className="quiet">Contribution is price, trading, income and fees. Currency is worked out for the whole book.</p>
      {opened && <Drawer key={opened} instrumentId={opened} onClose={() => change({ instrument: '' })} />}
    </>
  )
}

function Row({ holding: h, onOpen }: { holding: Holding; onOpen: () => void }) {
  return (
    <tr>
      <th scope="row">
        <button type="button" className="plain-button" aria-haspopup="dialog" onClick={onOpen}>
          {h.symbol ?? h.instrumentId}
        </button>{' '}
        {h.symbol && <span className="quiet">{h.instrumentId}</span>}
      </th>
      <td className="number">{digits(h.units)}</td>
      <td className="number">{money(h.valueUsd, '$')}</td>
      <td className="number">{money(h.localDriversGbp, '£', true)}</td>
      <td className="number">{digits(h.priceUsd)}</td>
      <td className="number">{money(h.valueGbp, '£')}</td>
      <td className="number">
        {h.weightPct}% {h.overLimit && <Badge text="Over limit" tone="warn" />}
      </td>
    </tr>
  )
}

/** The browser's own dialog: it keeps focus inside, closes on Escape and gives focus back to the button. */
function Drawer({ instrumentId, onClose }: { instrumentId: string; onClose: () => void }) {
  const { book, run, scope } = useRun()
  const dialog = useRef<HTMLDialogElement>(null)
  useLayoutEffect(() => {
    const element = dialog.current
    element?.showModal()
    return () => element?.close()
  }, [])
  const trace = useQuery({
    queryKey: [...scope, 'instrument', instrumentId],
    queryFn: ({ signal }) => api.instrument(book.id, run.id, instrumentId, signal),
    staleTime: Infinity,
  })
  return (
    <dialog
      ref={dialog}
      className="drawer"
      aria-labelledby="drawer-title"
      // The page closes it. If the browser went first, a click in between would be undone by the late event.
      onCancel={(e) => {
        e.preventDefault()
        onClose()
      }}
      onClose={onClose} // Only for a browser that closes it anyway.
    >
      <div className="drawer-head">
        <h2 id="drawer-title">{instrumentId}</h2>
        <button type="button" onClick={onClose}>
          Close
        </button>
      </div>
      <Answer query={trace} what={instrumentId}>
        {(t) => <InstrumentTrace trace={t} />}
      </Answer>
    </dialog>
  )
}
