import type { Exception, Problem, Run } from './api/client'

/** The server sends UTC. Shown as UTC and labelled, so nobody has to guess the zone. */
export function utc(instant: string): string {
  return `${instant.slice(0, 10)} ${instant.slice(11, 16)} UTC`
}

/** The same to the last digit the server sent. */
export const exact = (instant: string) => instant.replace('T', ' ').replace('Z', ' UTC')

export type Tone = 'bad' | 'warn' | 'good' | 'plain'

/** Data first, risk separately: a clean close can still breach a limit, and a blocked one proves nothing. */
export function runState(run: Pick<Run, 'job' | 'data'>): { text: string; tone: Tone } {
  switch (run.job) {
    case 'QUEUED':
      return { text: 'Waiting to calculate', tone: 'plain' }
    case 'RUNNING':
      return { text: 'Calculating', tone: 'plain' }
    case 'FAILED':
      return { text: 'Calculation failed', tone: 'bad' }
    case 'SUCCEEDED':
  }
  switch (run.data) {
    case 'BLOCKED':
      return { text: 'Blocked', tone: 'bad' }
    case 'INVALID':
      return { text: 'Invalid inputs', tone: 'bad' }
    case 'READY_FOR_REVIEW':
      return { text: 'Ready for review', tone: 'good' }
    default:
      return { text: 'Unknown', tone: 'bad' }
  }
}

export function riskState(run: Pick<Run, 'risk'>): { text: string; tone: Tone } {
  switch (run.risk) {
    case 'BREACH':
      return { text: 'Limit breach', tone: 'warn' }
    case 'CLEAR':
      return { text: 'Within limit', tone: 'good' }
    case 'PROVISIONAL':
      return { text: 'Provisional', tone: 'plain' }
    case 'UNAVAILABLE':
      return { text: 'Unavailable', tone: 'plain' }
    default:
      return { text: 'Not known yet', tone: 'plain' }
  }
}

export function reviewState(run: Pick<Run, 'review'>): { text: string; tone: Tone } {
  switch (run.review) {
    case 'SUBMITTED':
      return { text: 'Waiting for a reviewer', tone: 'warn' }
    case 'REJECTED':
      return { text: 'Rejected', tone: 'bad' }
    case 'APPROVED':
      return { text: 'Approved, not published', tone: 'plain' }
    case 'PUBLISHED':
      return { text: 'Published', tone: 'good' }
    default:
      return { text: 'Not submitted', tone: 'plain' }
  }
}

export function words(code: string): string {
  const text = code.replaceAll('_', ' ').toLowerCase()
  return (text.charAt(0).toUpperCase() + text.slice(1)).replace(/\bfx\b/gi, 'FX')
}

/** Says where each problem is and never what the cell held, so the file can be sent to the source. */
export function problemsCsv(problems: Problem[]): string {
  const rows = problems.map((p) => [p.file, p.row, p.line, p.field, p.code, p.message, p.originalRow])
  return [['file', 'row', 'line', 'column', 'code', 'message', 'row_of_export'], ...rows]
    .map((row) => row.map(cell).join(','))
    .join('\r\n')
    .concat('\r\n')
}

function cell(value: string | number | undefined): string {
  const text = String(value ?? '')
  // A spreadsheet would run text that starts like a formula.
  const safe = /^[=+\-@\t\r]/.test(text) ? `'${text}` : text
  return /[",\r\n]/.test(safe) ? `"${safe.replaceAll('"', '""')}"` : safe
}

const PENDING: Run['job'][] = ['QUEUED', 'RUNNING']

/** How long to wait before asking again: soon at first, then less often. False once nothing is pending. */
export function pollDelay(runs: Pick<Run, 'job' | 'recordedAt'>[], now: number): number | false {
  const started = runs.filter((r) => PENDING.includes(r.job)).map((r) => Date.parse(r.recordedAt))
  if (started.length === 0) return false
  return Math.min(15_000, Math.max(1_000, (now - Math.max(...started)) / 4))
}

/** Adds separators to the server's own digits. Nothing is parsed as a number, so nothing can be rounded. */
export function digits(value: string): string {
  const [, sign, whole = '', rest = ''] = /^([+-]?)(\d+)(\.\d+)?$/.exec(value) ?? []
  if (!whole) return value
  return (sign === '-' ? '−' : '') + whole.replace(/\B(?=(\d{3})+$)/g, ',') + rest
}

const isZero = (value: string) => /^[+-]?0*\.?0*$/.test(value)
export const isNegative = (value: string) => value.startsWith('-') && !isZero(value)

/** An amount with its currency sign. A signed one also shows a plus, so direction never depends on colour. */
export function money(value: string | undefined, symbol: string, signed = false): string {
  if (value === undefined) return '–'
  const text = digits(value)
  const plus = signed && !text.startsWith('−') && !isZero(value) ? '+' : ''
  return text.startsWith('−') ? `−${symbol}${text.slice(1)}` : `${plus}${symbol}${text}`
}

const SIGNS: Record<string, string> = { EUR: '€', GBP: '£', USD: '$' }

/** What goes before an amount. A currency without a sign here is named. */
export const signOf = (currency = 'USD') => SIGNS[currency] ?? `${currency} `

/** Moves the decimal point in the text itself: "-0.2" is "-20", and "-12.5" is "-0.125". */
function shift(value: string, places: number): string {
  const [, sign = '', whole = '', part = ''] = /^([+-]?)(\d+)(?:\.(\d+))?$/.exec(value) ?? []
  const room = Math.abs(places)
  const all = '0'.repeat(room) + whole + part + '0'.repeat(room)
  const point = room + whole.length + places
  const before = all.slice(0, point).replace(/^0+(?=\d)/, '')
  const after = all.slice(point).replace(/0+$/, '')
  const text = after ? `${before}.${after}` : before
  return sign === '-' && !isZero(text) ? `-${text}` : text
}

export const toPercent = (fraction: string) => shift(fraction, 2)

/** Undefined if the text is not a percentage. The server still decides whether it is allowed. */
export function toFraction(percent: string): string | undefined {
  const text = percent.trim().replace('−', '-')
  return /^[+-]?\d{1,4}(\.\d{1,8})?$/.test(text) ? shift(text, -2) : undefined
}

export const sameNumber = (a: string, b: string) => shift(a, 0) === shift(b, 0)

/** One line on what is wrong, from the server's own figures. */
export function describe(e: Exception): { title: string; expected?: string; observed?: string; difference?: string } {
  switch (e.kind) {
    case 'CASH':
      return {
        title: `Cash${e.currency ? ` in ${e.currency}` : ''} differs from the statement`,
        expected: e.expected === undefined ? 'Not in the book' : money(e.expected, signOf(e.currency)),
        observed: e.reported === undefined ? 'Not in the statement' : money(e.reported, signOf(e.currency)),
        difference: e.difference === undefined ? undefined : money(e.difference, signOf(e.currency), true),
      }
    case 'UNITS':
      return {
        title: `Units of ${e.instrumentId} differ from the statement`,
        expected: e.expected === undefined ? 'Not in the book' : `${digits(e.expected)} units`,
        observed: e.reported === undefined ? 'Not in the statement' : `${digits(e.reported)} units`,
        difference: e.difference === undefined ? undefined : `${digits(e.difference)} units`,
      }
    case 'VALUATION':
      return {
        title: `${words(e.measure ?? '')} differs from the external valuation`,
        expected: money(e.atlasGbp, '£'), observed: money(e.externalGbp, '£'),
        difference: money(e.differenceGbp, '£', true),
      }
    case 'OPENING':
      return {
        title: `Opening ${words(e.item ?? '').toLowerCase()}${e.instrumentId ? ` of ${e.instrumentId}` : e.currency ? ` in ${e.currency}` : ''} differs from the previous close`,
        expected: digits(e.previousClose ?? ''), observed: digits(e.opening ?? ''),
      }
    case 'PREVIOUS_CLOSE':
      return { title: `No usable previous close: ${words(e.reason ?? '').toLowerCase()}` }
    case 'RESIDUAL':
      return { title: 'The lines do not add up to the P&L', difference: money(e.amountGbp, '£', true) }
    case 'WEIGHT':
      return {
        title: `${e.instrumentId} is above the single-name limit`,
        expected: `At most ${toPercent(e.limit ?? '')}%`, observed: `${e.actualPct}%`,
      }
    default:
      return { title: words(e.kind) }
  }
}
