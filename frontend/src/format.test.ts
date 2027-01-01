import { expect, test } from 'vitest'
import type { Run } from './api/client'
import { describe, digits, isNegative, money, pollDelay, problemsCsv, riskState, runState, sameNumber, toFraction, toPercent, utc, words } from './format'
import { filterFrom } from './pages/RunsPage'

const run = (changes: Partial<Run>): Run => ({
  id: 'r',
  openingDate: '2025-01-02',
  closingDate: '2025-01-03',
  knowledgeCutoff: '2025-01-04T08:00:00Z',
  revision: 1,
  job: 'SUCCEEDED',
  data: 'READY_FOR_REVIEW',
  risk: 'CLEAR',
  openingSuperseded: false,
  openingRejected: false,
  rulesReplaced: false,
  rateReplaced: false,
  sessionRemoved: false,
  recordedAt: '2025-01-04T09:00:00Z',
  method: 1,
  submittedBy: 'ana',
  timing: { declaredCutoff: '2025-01-04T08:00:00Z' },
  review: 'DRAFT', ...changes,
})

test('a breach stays visible when the data is ready, and blocked data is never called ready', () => {
  expect(runState(run({ risk: 'BREACH' })).text).toBe('Ready for review')
  expect(riskState(run({ risk: 'BREACH' })).text).toBe('Limit breach')
  expect(runState(run({ data: 'BLOCKED', risk: 'PROVISIONAL' })).text).toBe('Blocked')
  expect(riskState(run({ data: 'BLOCKED', risk: 'PROVISIONAL' })).text).toBe('Provisional')
  expect(runState(run({ job: 'FAILED', data: undefined, risk: undefined })).text).toBe('Calculation failed')
  expect(riskState(run({ job: 'QUEUED', data: undefined, risk: undefined })).text).toBe('Not known yet')
})

test('times are labelled with their zone', () => {
  expect(utc('2025-01-04T08:00:00.123Z')).toBe('2025-01-04 08:00 UTC')
})

test('codes read as words', () => {
  expect(words('CONTROL_POSITIONS')).toBe('Control positions')
  expect(words('CLOSING_FX')).toBe('Closing FX')
  expect(words('FX')).toBe('FX')
})

test('the problem list is safe to open in a spreadsheet', () => {
  const csv = problemsCsv([
    { code: 'X', file: '=cmd.csv', row: 2, line: 3, field: 'basis', message: 'Say "why", please', originalRow: 7 },
    { code: 'Y', message: 'No file' },
  ])
  expect(csv.split('\r\n')).toEqual([
    'file,row,line,column,code,message,row_of_export',
    `'=cmd.csv,2,3,basis,X,"Say ""why"", please",7`,
    ',,,,Y,No file,',
    '',
  ])
})

test('polling slows down and then stops', () => {
  const queued = run({ job: 'QUEUED' })
  const at = (seconds: number) => Date.parse(queued.recordedAt) + seconds * 1000
  expect(pollDelay([queued], at(1))).toBe(1000)
  expect(pollDelay([queued], at(20))).toBe(5000)
  expect(pollDelay([queued], at(3600))).toBe(15000)
  expect(pollDelay([queued], at(-3600))).toBe(1000) // This computer's clock is behind the server's.
  expect(pollDelay([run({})], at(1))).toBe(false)
})

test('filters come from the URL, and nonsense in it is ignored', () => {
  expect(filterFrom(new URLSearchParams('status=blocked&breach=1&from=2025-01-02&by=ana&superseded=1'))).toEqual({
    data: 'BLOCKED',
    risk: 'BREACH',
    from: '2025-01-02',
    to: undefined,
    submittedBy: 'ana',
    current: false,
  })
  expect(filterFrom(new URLSearchParams('status=constructor&from=yesterday&to=2025-99-99'))).toEqual({ current: true })
})

test('amounts keep every digit the server sent, and show their direction as text', () => {
  expect(money('28485.16', '£')).toBe('£28,485.16')
  expect(money('-5522.92', '£', true)).toBe('−£5,522.92')
  expect(money('805.84', '£', true)).toBe('+£805.84')
  expect(money('0.00', '£', true)).toBe('£0.00')
  expect(money(undefined, '£')).toBe('–')
  // A number type would lose the last digits of both.
  expect(digits('12345678901234567.123456789012')).toBe('12,345,678,901,234,567.123456789012')
  expect(isNegative('-0.00')).toBe(false)
})

test('percentages become fractions by moving the point, without arithmetic', () => {
  for (const [percent, fraction] of [['-20', '-0.2'], ['-5', '-0.05'], ['12.5', '0.125'], ['0', '0'], ['-100', '-1'], ['0.1', '0.001'], ['-0', '0']]) {
    expect(toFraction(percent!)).toBe(fraction)
  }
  expect(toFraction('−20')).toBe('-0.2')
  for (const bad of ['', 'abc', '1e2', '-', '1,5', '20%']) expect(toFraction(bad)).toBeUndefined()
  expect(toPercent('-0.20')).toBe('-20')
  expect(toPercent('0.757302410845125')).toBe('75.7302410845125')
  expect(toPercent('1')).toBe('100')
  expect(sameNumber('-0.20', '-0.2')).toBe(true)
  expect(sameNumber('-0.20', '-0.02')).toBe(false)
})

test('a missing row is never described as zero', () => {
  const d = describe({ id: 'x1', kind: 'UNITS', instrumentId: 'I', reported: '5' })
  expect(d.expected).toBe('Not in the book')
  expect(d.difference).toBeUndefined()
})
