import { readdirSync, readFileSync } from 'node:fs'
import { expect, test } from 'vitest'
import type { MappingField } from './api/client'
import {
  addKind, definition, hasOptional, describe as says, isDecided, newMapping, parse, readable, removeKind, sentences, shareColumn,
  splitColumn, undecided, unfinished, usedBy, withOptional, withType, type Mapping, type Rule,
} from './mapping'

const field = (name: string, kind: MappingField['kind']): MappingField => ({ name, kind, choices: [], optional: false })
const ACTIVITY = [
  field('event_id', 'EVENT_ID'), field('occurred_at', 'TIME'), field('sequence', 'SEQUENCE'), field('type', 'TEXT'),
  field('instrument_id', 'TEXT'), field('units', 'NUMBER'), field('price', 'NUMBER'), field('fee', 'NUMBER'), field('amount', 'NUMBER'),
]
const activity = (): Mapping => ({
  ...newMapping(), role: 'ACTIVITY', detect: ['A'], columns: Object.fromEntries(ACTIVITY.map((f) => [f.name, null])),
})

test('every example mapping comes back as it was, and nothing in it is undecided', () => {
  let seen = 0
  for (const layout of ['comma', 'semicolon']) {
    for (const file of readdirSync(`../example/layouts/${layout}`).filter((f) => f.endsWith('.mapping.json'))) {
      const text = readFileSync(`../example/layouts/${layout}/${file}`, 'utf8')
      const mapping = parse(text)
      expect(JSON.parse(definition(mapping))).toEqual({ columns: {}, ...JSON.parse(text) })
      if (mapping.role === 'ACTIVITY') expect(undecided(mapping, ACTIVITY)).toEqual([])
      expect(sentences(mapping).every(([what, text]) => what && text && !text.includes('undefined'))).toBe(true)
      seen++
    }
  }
  expect(seen).toBe(10)
})

test('a rule is only decided once everything it needs was said', () => {
  const time = field('occurred_at', 'TIME')
  const units = field('units', 'NUMBER')
  expect(isDecided(null, units)).toBe(false)
  expect(isDecided({ from: '' }, units)).toBe(false)
  expect(isDecided({ constant: '' }, units)).toBe(true)
  expect(isDecided({ from: 'Day' }, field('as_of', 'DATE'))).toBe(false)
  expect(isDecided({ from: 'Day', pattern: 'yyyy' }, time)).toBe(false)
  expect(isDecided({ from: 'Day', pattern: 'yyyy XXX' }, time)).toBe(true)
  expect(isDecided({ from: ['Day', ''], pattern: 'yyyy', zone: 'UTC' }, time)).toBe(false)
  expect(isDecided({ from: 'Pieces', sign_from: 'Side', positive: ['Buy'], negative: [] }, units)).toBe(false)
  expect(isDecided({ from: 'Kind', values: {} }, field('type', 'TEXT'))).toBe(false)
})

test('what is undecided is listed, and is empty and not guessed in the first look', () => {
  const draft = addKind(activity())
  const open = undecided({ ...draft, detect: [], format: { ...draft.format, footer: { column: 'A', values: [] } } }, ACTIVITY)
  expect(open).toContain('Event id')
  expect(open).toContain('which rows a kind is for')
  expect(open).toContain('Units of rows with no value yet')
  expect(open).toContain('how to recognise the total')
  expect(open).toContain('the columns that tell this export from others')
  const sent = JSON.parse(unfinished({ ...draft, rows: [{ ...draft.rows![0]!, when: { column: 'Kind', values: ['Buy'] } }] }, ACTIVITY))
  expect(sent.columns.event_id).toEqual({ constant: '' })
  expect(sent.rows[0].columns.units).toEqual({ constant: '' })
})

test('a column is never in both places, and keeps its rule when it moves', () => {
  let m = addKind(activity())
  expect(Object.keys(m.columns)).toEqual(['event_id', 'occurred_at', 'sequence'])
  m = addKind(shareColumn(m, 'event_id', { from: 'Ref' }))
  m = splitColumn(m, 'event_id')
  expect('event_id' in m.columns).toBe(false)
  expect(m.rows!.map((k) => k.columns.event_id)).toEqual([{ from: 'Ref' }, { from: 'Ref' }])
  m = shareColumn(m, 'event_id', { derived: true })
  expect(m.rows!.some((k) => 'event_id' in k.columns)).toBe(false)
  m = removeKind(removeKind(m, 1), 0)
  expect(m.rows).toBeUndefined()
  expect(Object.keys(m.columns).sort()).toEqual(ACTIVITY.map((f) => f.name).sort())
})

test('choosing a type never overwrites what a person decided', () => {
  const rules = withType({ type: null, units: null, price: { from: 'Quote' }, fee: null, amount: null }, 'FLOW')
  expect(rules).toEqual({ type: { constant: 'FLOW' }, units: { constant: '' }, price: { from: 'Quote' }, fee: { constant: '' }, amount: null })
})

test('rules and problems are sentences', () => {
  expect(says({ from: 'Pieces', sign_from: 'Side', positive: ['Buy'], negative: ['Sell', 'Short'] }))
    .toBe('Column Pieces, positive if Side is Buy, negative if it is Sell or Short')
  expect(says({ from: 'Tax', sign: 'NEGATIVE' })).toBe('Column Tax, always negative')
  expect(says({ from: 'Ref', suffix: '-tax' })).toBe('Column Ref, followed by -tax')
  const m = { ...activity(), rows: [{ when: { column: '', values: [] }, columns: {} }, { when: { column: 'Kind', values: ['Buy'] }, columns: {} }] }
  expect(readable('mapping.rows[0].columns.fee.from must be a string', m)).toBe('Rows with Buy, fee.from must be a string')
  expect(readable('mapping.columns.occurred_at.zone must be a place', m)).toBe('Occurred at.zone must be a place')
})

test('an instrument that is looked up is decided, described and uses its columns', () => {
  const id = ACTIVITY.find((f) => f.name === 'instrument_id')!
  const ticker = (venue: Rule): Rule => ({ identifier: 'TICKER', from: 'Paper', venue })
  expect(isDecided({ identifier: 'ISIN', from: 'Paper' }, id)).toBe(true)
  expect(isDecided({ identifier: 'ISIN', from: '' }, id)).toBe(false)
  expect(isDecided(ticker({ constant: '' }), id)).toBe(false)
  expect(isDecided(ticker({ constant: 'XNAS' }), id)).toBe(true)
  expect(isDecided(ticker({ from: '' }), id)).toBe(false)
  expect(isDecided(ticker({ from: 'Place' }), id)).toBe(true)
  expect(usedBy(ticker({ from: 'Place' }))).toEqual(['Paper', 'Place'])
  expect(says({ identifier: 'ISIN', from: 'Paper' })).toBe('The instrument with the ISIN in column Paper')
  expect(says(ticker({ constant: 'XNAS' }))).toBe('The instrument with the ticker in column Paper at XNAS')
  expect(says(ticker({ from: 'Place' }))).toBe('The instrument with the ticker in column Paper at the exchange in column Place')
  expect(says({ identifier: 'SOURCE_CODE', from: 'Code' })).toBe("The instrument with the source's own code in column Code")
})

test('the columns for a second currency are asked for together or not at all', () => {
  const extra = ['currency', 'other_currency', 'other_amount'].map((n) => ({ ...field(n, 'TEXT'), optional: true }))
  const all = [...ACTIVITY, ...extra]
  const before = addKind(activity())
  expect(hasOptional(before, all)).toBe(false)
  expect(undecided(before, all)).not.toContain('Currency')

  const wide = withOptional(before, all, true)
  expect(hasOptional(wide, all)).toBe(true)
  expect(undecided(wide, all)).toEqual(expect.arrayContaining(['Currency', 'Other currency', 'Other amount']))
  const split = splitColumn(wide, 'other_amount')
  expect(hasOptional({ ...split, columns: {} }, all)).toBe(true)
  expect(withOptional(split, all, false)).toEqual(before)
})

test('a conversion has no instrument, units or price to decide', () => {
  expect(withType({ type: null, instrument_id: null, units: null, price: null, fee: null }, 'CONVERSION'))
    .toEqual({ type: { constant: 'CONVERSION' }, instrument_id: { constant: '' }, units: { constant: '' }, price: { constant: '' }, fee: null })
})
