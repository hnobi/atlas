import { useEffect, useRef, type ReactNode } from 'react'
import { ApiError } from './api/client'
import type { Tone } from './format'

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
