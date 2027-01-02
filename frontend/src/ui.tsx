import { useEffect, useRef, type ReactNode } from 'react'
import { ApiError, type Money } from './api/client'
import { money, type Tone } from './format'

/** Names the page and moves focus to it, so a keyboard or screen reader user knows the page changed. */
export function PageTitle({ children }: { children: string }) {
  const heading = useRef<HTMLHeadingElement>(null)
  useEffect(() => {
    document.title = `${children} – Atlas`
    heading.current?.focus()
  }, [children])
  return (
    <h1 ref={heading} tabIndex={-1}>
      {children}
    </h1>
  )
}

export function Badge({ text, tone }: { text: string; tone: Tone }) {
  return <span className={`badge ${tone}`}>{text}</span>
}

/** Wide tables scroll inside their own box, which the keyboard can reach. */
export function TableBox({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="table-box" role="region" aria-label={label} tabIndex={0}>
      {children}
    </div>
  )
}

export function Loading({ what }: { what: string }) {
  return (
    <p role="status" className="loading">
      Loading {what}…
    </p>
  )
}

export function Failure({ error, onRetry, safe }: { error: Error; onRetry?: () => void; safe?: string }) {
  const known = error instanceof ApiError ? error : undefined
  return (
    <div role="alert" className="failure">
      <p>
        <strong>{known?.message ?? 'Something went wrong on this page'}.</strong> {known?.status === 0 && safe}
      </p>
      {known?.traceId && <p className="quiet">Trace ID {known.traceId}</p>}
      {onRetry && (
        <button type="button" onClick={onRetry}>
          Try again
        </button>
      )}
    </div>
  )
}

const SIGNS: Record<string, string> = { EUR: '€', GBP: '£', USD: '$' }

/** An amount that brings its currency along, so no page has to know which one it is. */
export function Amount({ of, signed = false }: { of: Money; signed?: boolean }) {
  return <>{money(of.amount, SIGNS[of.currency] ?? `${of.currency} `, signed)}</>
}

export function Fact({ name, children }: { name: string; children: ReactNode }) {
  return (
    <div>
      <dt>{name}</dt>
      <dd>{children}</dd>
    </div>
  )
}

/** Shows an answer, or that it is loading, or why it failed. Never an older answer in its place. */
export function Answer<T>({ query, what, children }: {
  query: { data: T | undefined; error: Error | null; refetch: () => unknown }
  what: string
  children: (data: T) => ReactNode
}) {
  if (query.data !== undefined) return <>{children(query.data)}</>
  if (query.error) return <Failure error={query.error} onRetry={() => void query.refetch()} />
  return <Loading what={what} />
}
