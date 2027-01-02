import type { MappingField } from './api/client'
import { words } from './format'

/** What kind of name an export has for an instrument. */
export type Scheme = 'ISIN' | 'TICKER' | 'FIGI' | 'SOURCE_CODE'
export const SCHEMES: Record<Scheme, string> = { ISIN: 'ISIN', TICKER: 'Ticker', FIGI: 'FIGI', SOURCE_CODE: 'Code of the source' }

/** One rule, in the shape that the server reads. */
export interface Rule {
  constant?: string
  row_order?: 'AS_LISTED'
  derived?: true
  from?: string | string[]
  pattern?: string
  zone?: string
  sign?: 'NEGATIVE'
  sign_from?: string
  positive?: string[]
  negative?: string[]
  values?: Record<string, string>
  identifier?: Scheme
  venue?: Rule
  suffix?: string
}

export interface Match {
  column: string
  values: string[]
}

/** Null where nobody has decided yet. A column that is in the kinds is not among the shared ones. */
export type Rules = Record<string, Rule | null>

export interface RowKind {
  when: Match
  unless_zero?: string
  columns: Rules
}

/** The same fields as a mapping file, so that nothing is lost between the two. */
export interface Mapping {
  mapping_id: string
  version: string
  source: string
  role: string
  format: { delimiter: string; encoding: string; header_row: number; decimal: string; grouping?: string; footer?: Match }
  detect: string[]
  columns: Rules
  rows?: RowKind[]
}

export const NAME = /^[a-z0-9][a-z0-9-]{0,59}$/

export const newMapping = (): Mapping => ({
  mapping_id: '', version: '1', source: '', role: '',
  format: { delimiter: ',', encoding: 'UTF-8', header_row: 1, decimal: '.' }, detect: [], columns: {},
})

/** A saved mapping holds no undecided rule, but it may leave the shared columns out. */
export function parse(definition: string): Mapping {
  const saved = JSON.parse(definition) as Mapping
  return { ...saved, columns: saved.columns ?? {} }
}

export const columnsOf = (rule: Rule) => (rule.from === undefined ? [] : [rule.from].flat())

/** Also those that say at which exchange it trades. */
export const usedBy = (rule: Rule) => [...columnsOf(rule), ...(rule.venue ? columnsOf(rule.venue) : []), ...(rule.sign_from ? [rule.sign_from] : [])]

const nonempty = (all?: string[]) => (all?.length ?? 0) > 0

/** Whether a person has said all that this rule needs. The server decides whether it makes sense. */
export function isDecided(rule: Rule | null | undefined, field: MappingField): boolean {
  if (!rule) return false
  if (rule.constant !== undefined || rule.row_order || rule.derived) return true
  if (columnsOf(rule).length === 0 || columnsOf(rule).includes('')) return false
  if (field.kind === 'DATE') return !!rule.pattern
  if (field.kind === 'TIME') return !!rule.pattern && (rule.pattern.includes('X') || !!rule.zone)
  if (rule.identifier) return rule.identifier !== 'TICKER' || (rule.venue?.constant !== '' && isDecided(rule.venue, field))
  if (rule.sign_from !== undefined) return rule.sign_from !== '' && nonempty(rule.positive) && nonempty(rule.negative)
  return rule.values === undefined || Object.keys(rule.values).length > 0
}

export const kindName = (kind: RowKind) => `Rows with ${kind.when.values.join(' or ') || 'no value yet'}`

const isMatch = (m: Match) => m.column !== '' && m.values.length > 0

/** What is still open, in words. A mapping can only be saved once this is empty. */
export function undecided(m: Mapping, fields: MappingField[]): string[] {
  const open: string[] = []
  for (const f of fields) {
    if (f.name in m.columns && !isDecided(m.columns[f.name], f)) open.push(words(f.name))
  }
  m.rows?.forEach((kind) => {
    if (!isMatch(kind.when)) open.push('which rows a kind is for')
    for (const f of fields) {
      if (f.name in kind.columns && !isDecided(kind.columns[f.name], f)) open.push(`${words(f.name)} of ${kindName(kind).toLowerCase()}`)
    }
  })
  if (m.format.footer && !isMatch(m.format.footer)) open.push('how to recognise the total')
  if (m.detect.length === 0) open.push('the columns that tell this export from others')
  return open
}

/** For a first look: what is undecided stays empty in the result. The page says that it is not finished. */
export function unfinished(m: Mapping, fields: MappingField[]): string {
  const filled = (rules: Rules) =>
    Object.fromEntries(Object.entries(rules).map(([name, rule]) =>
      [name, isDecided(rule, fields.find((f) => f.name === name)!) ? rule : { constant: '' }]))
  return definition({
    ...m,
    mapping_id: NAME.test(m.mapping_id) ? m.mapping_id : 'unnamed',
    format: { ...m.format, footer: m.format.footer && isMatch(m.format.footer) ? m.format.footer : undefined },
    columns: filled(m.columns),
    rows: m.rows?.filter((k) => isMatch(k.when)).map((k) => ({ ...k, columns: filled(k.columns) })),
  })
}

export const definition = (m: Mapping) => `${JSON.stringify(m, null, 2)}\n`

/** Columns that usually depend on the kind of row. The person can change each of them. */
const SHARED_IN_ACTIVITY = ['event_id', 'occurred_at', 'sequence']

export function addKind(m: Mapping): Mapping {
  if (m.rows) {
    const like = m.rows[m.rows.length - 1]!
    return { ...m, rows: [...m.rows, { when: { column: like.when.column, values: [] },
      columns: Object.fromEntries(Object.keys(like.columns).map((c) => [c, null])) }] }
  }
  const moves = m.role === 'ACTIVITY' ? Object.keys(m.columns).filter((c) => !SHARED_IN_ACTIVITY.includes(c)) : []
  return {
    ...m,
    columns: Object.fromEntries(Object.entries(m.columns).filter(([c]) => !moves.includes(c))),
    rows: [{ when: { column: '', values: [] }, columns: Object.fromEntries(moves.map((c) => [c, m.columns[c] ?? null])) }],
  }
}

/** Without any kind left, its columns are open again for all rows. */
export function removeKind(m: Mapping, index: number): Mapping {
  const rows = m.rows!.filter((_, i) => i !== index)
  if (rows.length > 0) return { ...m, rows }
  const back = Object.fromEntries(Object.keys(m.rows![0]!.columns).map((c) => [c, null]))
  return { ...m, columns: { ...m.columns, ...back }, rows: undefined }
}

/** The column is decided for each kind of row from now on, and starts with what was decided for all. */
export function splitColumn(m: Mapping, column: string): Mapping {
  const { [column]: before, ...columns } = m.columns
  return { ...m, columns, rows: m.rows!.map((k) => ({ ...k, columns: { ...k.columns, [column]: before ?? null } })) }
}

export function shareColumn(m: Mapping, column: string, rule: Rule | null): Mapping {
  return {
    ...m,
    columns: { ...m.columns, [column]: rule },
    rows: m.rows?.map((k) => {
      const { [column]: _, ...columns } = k.columns
      return { ...k, columns }
    }),
  }
}

/** Columns that only some exports have, such as a second currency. Atlas wants all of them or none. */
export const hasOptional = (m: Mapping, fields: MappingField[]) =>
  fields.some((f) => f.optional && [m, ...(m.rows ?? [])].some((r) => f.name in r.columns))

export function withOptional(m: Mapping, fields: MappingField[], wanted: boolean): Mapping {
  const optional = fields.filter((f) => f.optional).map((f) => f.name)
  const without = (rules: Rules) => Object.fromEntries(Object.entries(rules).filter(([c]) => !optional.includes(c)))
  const open = wanted ? Object.fromEntries(optional.map((c) => [c, null])) : {}
  return { ...m, columns: { ...without(m.columns), ...open }, rows: m.rows?.map((k) => ({ ...k, columns: without(k.columns) })) }
}

/** Atlas refuses these columns for such an event, so there is nothing to decide. What was decided is kept. */
const EMPTY_FOR: Record<string, string[]> = {
  FLOW: ['instrument_id', 'units', 'price', 'fee'],
  TRADE: ['amount'],
  CONVERSION: ['instrument_id', 'units', 'price'],
  INCOME: ['units', 'price', 'fee'],
  FEE: ['units', 'price', 'fee'],
  TAX: ['units', 'price', 'fee'],
  INTEREST: ['instrument_id', 'units', 'price', 'fee'],
}

export function withType(rules: Rules, type: string): Rules {
  const empty = (EMPTY_FOR[type] ?? []).filter((c) => c in rules && rules[c] === null)
  return { ...rules, type: { constant: type }, ...Object.fromEntries(empty.map((c) => [c, { constant: '' }])) }
}

const list = (all: string[] = []) => all.join(' or ')

/** A rule as a sentence, for the person who has to agree to it. */
export function describe(rule: Rule): string {
  if (rule.constant !== undefined) return rule.constant === '' ? 'Left empty' : `Always ${rule.constant}`
  if (rule.row_order) return 'The order of the rows in the export'
  if (rule.identifier) {
    const at = rule.venue && (rule.venue.constant ? ` at ${rule.venue.constant}` : ` at the exchange in ${describe(rule.venue).replace(/^C/, 'c')}`)
    return `The instrument with the ${rule.identifier === 'SOURCE_CODE' ? 'source\'s own code' : SCHEMES[rule.identifier].replace('Ticker', 'ticker')} in column ${columnsOf(rule)[0]}${at ?? ''}`
  }
  const ending = rule.suffix ? `, followed by ${rule.suffix}` : ''
  if (rule.derived) return `Made from the content of the row${ending}`
  const parts = [`Column ${columnsOf(rule).join(' and ')}`]
  if (rule.pattern) parts.push(`written as ${rule.pattern}`)
  if (rule.zone) parts.push(`local time of ${rule.zone}`)
  if (rule.sign) parts.push('always negative')
  if (rule.sign_from) parts.push(`positive if ${rule.sign_from} is ${list(rule.positive)}, negative if it is ${list(rule.negative)}`)
  if (rule.values) parts.push(Object.entries(rule.values).map(([from, to]) => `${from} means ${to || 'empty'}`).join(', '))
  return parts.join(', ') + ending
}

export const DELIMITERS: Record<string, string> = { ',': 'Comma', ';': 'Semicolon', '\t': 'Tab', '|': 'Vertical bar' }
export const GROUPINGS: Record<string, string> = { ',': 'Comma', '.': 'Point', "'": 'Apostrophe', ' ': 'Space' }

/** Everything a mapping says, line by line, so that two versions can be compared. */
export function sentences(m: Mapping): [what: string, says: string][] {
  const f = m.format
  return [
    ['File', `${DELIMITERS[f.delimiter] ?? f.delimiter} between columns, ${f.encoding}, header in line ${f.header_row}`],
    ['Numbers', `Decimal ${f.decimal === ',' ? 'comma' : 'point'}, ${f.grouping ? `${GROUPINGS[f.grouping]!.toLowerCase()} between thousands` : 'no sign between thousands'}`],
    ['Passed over as a total', f.footer ? `Rows with ${f.footer.column} ${list(f.footer.values)}` : 'No row'],
    ['Recognised by', m.detect.join(', ')],
    ...Object.entries(m.columns).map(([c, r]): [string, string] => [words(c), describe(r!)]),
    ...(m.rows ?? []).flatMap((k): [string, string][] => {
      const name = `${kindName(k)} in ${k.when.column}${k.unless_zero ? `, if ${k.unless_zero} is not zero` : ''}`
      return Object.entries(k.columns).map(([c, r]) => [`${name}: ${words(c).toLowerCase()}`, describe(r!)])
    }),
  ]
}

/** The server names places in the file. A person on this page sees fields instead. */
export function readable(problem: string, m: Mapping): string {
  return problem
    .replace(/mapping\.rows\[(\d+)\](?:\.columns\.([a-z_]+))?/g, (_, i: string, column?: string) => {
      const kind = m.rows?.filter((k) => isMatch(k.when))[Number(i)]
      const name = kind ? kindName(kind) : `Kind ${Number(i) + 1}`
      return column ? `${name}, ${words(column).toLowerCase()}` : name
    })
    .replace(/mapping\.columns\.([a-z_]+)/g, (_, column: string) => words(column))
    .replace(/mapping\.format\.([a-z_]+)/g, (_, what: string) => words(what))
    .replace(/^mapping\.([a-z_]+)/, (_, what: string) => words(what))
}
