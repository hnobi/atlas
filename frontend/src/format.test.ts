import { expect, test } from 'vitest'
import type { Run } from './api/client'
import { pollDelay, problemsCsv, riskState, runState, utc, words } from './format'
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
  recordedAt: '2025-01-04T09:00:00Z',
  submittedBy: 'ana',
  ...changes,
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
    { code: 'X', file: '=cmd.csv', row: 2, line: 3, field: 'basis', message: 'Say "why", please' },
    { code: 'Y', message: 'No file' },
  ])
  expect(csv.split('\r\n')).toEqual([
    'file,row,line,column,code,message',
    `'=cmd.csv,2,3,basis,X,"Say ""why"", please"`,
    ',,,,Y,No file',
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
