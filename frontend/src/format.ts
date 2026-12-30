import type { Problem, Run } from './api/client'

/** The server sends UTC. Shown as UTC and labelled, so nobody has to guess the zone. */
export function utc(instant: string): string {
  return `${instant.slice(0, 10)} ${instant.slice(11, 16)} UTC`
}

export type Tone = 'bad' | 'warn' | 'good' | 'plain'

/** Data first, risk separately: a clean close can still breach a limit, and a blocked one proves nothing. */
export function runState(run: Run): { text: string; tone: Tone } {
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

export function riskState(run: Run): { text: string; tone: Tone } {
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

export function words(code: string): string {
  const text = code.replaceAll('_', ' ').toLowerCase()
  return (text.charAt(0).toUpperCase() + text.slice(1)).replace(/\bfx\b/gi, 'FX')
}

/** Says where each problem is and never what the cell held, so the file can be sent to the source. */
export function problemsCsv(problems: Problem[]): string {
  const rows = problems.map((p) => [p.file, p.row, p.line, p.field, p.code, p.message])
  return [['file', 'row', 'line', 'column', 'code', 'message'], ...rows]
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
export function pollDelay(runs: Run[], now: number): number | false {
  const started = runs.filter((r) => PENDING.includes(r.job)).map((r) => Date.parse(r.recordedAt))
  if (started.length === 0) return false
  return Math.min(15_000, Math.max(1_000, (now - Math.max(...started)) / 4))
}
