import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect, useId, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { api, ApiError, type MappingField, type Mappings, type SampleColumn } from '../api/client'
import { useBook } from '../App'
import { words } from '../format'
import {
  addKind, columnsOf, definition, DELIMITERS, GROUPINGS, hasOptional, kindName, NAME, newMapping, parse, readable, removeKind,
  SCHEMES, shareColumn, splitColumn, undecided, unfinished, usedBy, withOptional, withType, type Mapping, type Match, type RowKind, type Rule, type Scheme,
} from '../mapping'
import { keys, useSubject } from '../session'
import { Answer, Failure, PageTitle, TableBox } from '../ui'
import { ReadRows } from './FileReading'
import { useMapping } from './MappingPage'
import { MAY_NOT_CHANGE, useMappings } from './MappingsPage'

const PAUSE_MS = 400

/** Writes a new mapping, or the next version of one. What is saved is a draft that nobody uses. */
export function MappingEditor() {
  const { name, version } = useParams()
  const all = useMappings()
  const stored = useMapping(name ?? '', version ?? '', name !== undefined)
  const title = name ? `Change ${name}` : 'Write a mapping'
  return (
    <>
      <PageTitle>{title}</PageTitle>
      <p className="narrow-only notice">This page compares columns side by side. It is easier on a larger screen.</p>
      <Answer query={all} what="the sources">
        {(data) => !data.mayChange ? <p>{MAY_NOT_CHANGE}</p>
          : !name ? <Editor start={newMapping()} all={data} />
          : <Answer query={stored} what="this mapping">{(s) => <Editor start={parse(s.definition)} all={data} changes />}</Answer>}
      </Answer>
    </>
  )
}

/** Asks before a link or the browser throws the work away. */
function useUnsaved(unsaved: boolean) {
  useEffect(() => {
    if (!unsaved) return
    const leave = (e: BeforeUnloadEvent) => e.preventDefault()
    const click = (e: MouseEvent) => {
      const link = (e.target as Element).closest?.('a[href]')
      if (!link || link.getAttribute('href')!.startsWith('#') || link.getAttribute('target') === '_blank') return
      if (!window.confirm('This mapping is not saved. Leave it?')) {
        e.preventDefault()
        e.stopPropagation()
      }
    }
    window.addEventListener('beforeunload', leave)
    document.addEventListener('click', click, true)
    return () => {
      window.removeEventListener('beforeunload', leave)
      document.removeEventListener('click', click, true)
    }
  }, [unsaved])
}

function useLater(value: string): string {
  const [later, setLater] = useState(value)
  useEffect(() => {
    const timer = setTimeout(() => setLater(value), PAUSE_MS)
    return () => clearTimeout(timer)
  }, [value])
  return later
}

function Editor({ start, all, changes = false }: { start: Mapping; all: Mappings; changes?: boolean }) {
  const book = useBook()
  const subject = useSubject()
  const client = useQueryClient()
  const navigate = useNavigate()
  const [first] = useState(start)
  const [draft, setDraft] = useState(start)
  const [removed, setRemoved] = useState(0) // A later kind must not take over what was typed in a removed one.
  const [sample, setSample] = useState<{ id: string; file: File }>()
  const every = all.inputs.find((i) => i.role === draft.role)?.fields ?? []
  const more = hasOptional(draft, every)
  const fields = every.filter((f) => more || !f.optional)
  const versions = all.items.filter((m) => m.name === draft.mapping_id).map((m) => Number(m.version))
  const mapping: Mapping = { ...draft, version: String(Math.max(0, ...versions) + 1) }
  const taken = !changes && versions.length > 0
  const changed = JSON.stringify(draft) !== JSON.stringify(first)

  const asked = unfinished(mapping, fields)
  const later = useLater(asked)
  const test = useQuery({
    queryKey: [...keys.book(subject, book.id), 'mapping-test', sample?.id, later],
    queryFn: ({ signal }) => api.testMapping(book.id, sample!.file, later, signal),
    enabled: sample !== undefined,
    placeholderData: keepPreviousData, // The columns stay while somebody types. The result is hidden below.
    staleTime: Infinity,
    gcTime: 10_000,
  })
  const current = asked === later && !test.isPlaceholderData && !test.isFetching
  const save = useMutation({
    mutationFn: () => api.saveMapping(book.id, definition(mapping)),
    onSuccess: async (saved) => {
      await client.invalidateQueries({ queryKey: [...keys.book(subject, book.id), 'mappings'] })
      void navigate(`/books/${book.id}/mappings/${saved.name}/${saved.version}`)
    },
    onError: (e) => e instanceof ApiError && e.code === 'VERSION_TAKEN'
      && void client.invalidateQueries({ queryKey: [...keys.book(subject, book.id), 'mappings'] }),
  })
  useUnsaved(changed && !save.isPending && !save.isSuccess)

  const set = (part: Partial<Mapping>) => setDraft({ ...draft, ...part })
  const format = (part: Partial<Mapping['format']>) => set({ format: { ...draft.format, ...part } })
  // An answer about another file must not stay, and neither must one that failed.
  const columns = sample && !test.isError ? test.data?.columns : undefined
  const detected = draft.detect.length > 0
  useEffect(() => {
    // Every column with one name, as a start. Fewer make an export recognisable after its source adds or drops one.
    if (columns && columns.length > 1 && !detected && !changes) {
      const names = columns.map((c) => c.name)
      setDraft((d) => ({ ...d, detect: names.filter((n) => n && names.indexOf(n) === names.lastIndexOf(n)) }))
    }
    // Only for a new export or header, so that a person can still clear them one by one.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [columns?.map((c) => c.name).join('\n')])

  const open = undecided(draft, fields)
  const waiting = [
    !draft.source && 'the source', !draft.role && 'the input',
    !NAME.test(draft.mapping_id) && 'a name', ...open,
  ].filter(Boolean)
  const roles = all.sources.find((s) => s.name.toLowerCase() === draft.source.toLowerCase())?.roles ?? []
  return (
    <>
      <section aria-labelledby="what">
        <h2 id="what">1. What it is for</h2>
        <div className="statement">
          <label className="field">
            Source
            <select value={draft.source} disabled={changes} onChange={(e) => set({ source: e.target.value, role: '', columns: {}, rows: undefined })}>
              <option value="">Choose</option>
              {all.sources.map((s) => <option key={s.name}>{s.name}</option>)}
              {draft.source && !all.sources.some((s) => s.name === draft.source) && <option>{draft.source}</option>}
            </select>
          </label>
          <label className="field">
            Input
            <select value={draft.role} disabled={changes || !draft.source}
              onChange={(e) => {
                const chosen = all.inputs.find((i) => i.role === e.target.value)
                set({ role: e.target.value, rows: undefined, columns: Object.fromEntries((chosen?.fields ?? []).filter((f) => !f.optional).map((f) => [f.name, null])) })
              }}>
              <option value="">Choose</option>
              {(changes ? [draft.role] : roles).map((r) => <option key={r} value={r}>{words(r)}</option>)}
            </select>
          </label>
          <label className="field">
            Name of the mapping
            <input value={draft.mapping_id} readOnly={changes} maxLength={60} aria-describedby="name-help" onChange={(e) => set({ mapping_id: e.target.value })} />
          </label>
        </div>
        <p id="name-help" className={draft.mapping_id && (taken || !NAME.test(draft.mapping_id)) ? 'error' : 'quiet'}>
          {taken ? 'A mapping has this name already. Open that one to change it, or choose another name.'
            : `Small letters, digits and hyphens. This will be version ${mapping.version}.`}
        </p>
      </section>

      <section aria-labelledby="sample">
        <h2 id="sample">2. The export</h2>
        <p>Choose a file as the source sends it. Atlas reads it for this page and does not store it.</p>
        <label className="field">
          Sample export
          <input type="file" onChange={(e) => {
            const file = e.target.files?.[0]
            setSample(file && { id: crypto.randomUUID(), file })
          }} />
        </label>
        <div className="statement">
          <Choice label="Between columns" value={draft.format.delimiter} options={DELIMITERS} onChange={(delimiter) => format({ delimiter })} />
          <Choice label="Encoding" value={draft.format.encoding} options={{ 'UTF-8': 'UTF-8', 'WINDOWS-1252': 'Windows 1252' }} onChange={(encoding) => format({ encoding })} />
          <label className="field">
            Line with the column names
            <input type="number" min={1} max={50} value={draft.format.header_row} onChange={(e) => format({ header_row: Number(e.target.value) })} />
          </label>
          <Choice label="Decimal sign" value={draft.format.decimal} options={{ '.': 'Point', ',': 'Comma' }} onChange={(decimal) => format({ decimal })} />
          <Choice label="Between thousands" value={draft.format.grouping ?? ''} options={{ '': 'Nothing', ...GROUPINGS }} onChange={(g) => format({ grouping: g || undefined })} />
        </div>
        {!sample ? <p className="notice">The columns appear here once there is a file.</p>
          : test.isError ? <Failure error={test.error} onRetry={() => void test.refetch()} />
          : !columns ? <p role="status">Reading the export…</p>
          : columns.length === 1 && <p role="alert" className="notice warn">Only one column was found. Check what stands between the columns, and which line has their names.</p>}
      </section>

      {columns && draft.role && (
        <div className="mapper">
          <section aria-labelledby="columns">
            <h2 id="columns">Columns of the export</h2>
            <ExportColumns columns={columns} mapping={draft} />
            <Footer draft={draft} columns={columns} onChange={(footer) => format({ footer })} />
            <details>
              <summary>Columns that tell this export from others</summary>
              <p>An export is recognised if it has all of them.</p>
              <Ticks label="Recognised by" values={[...new Set([...columns.map((c) => c.name).filter(Boolean), ...draft.detect])]} chosen={draft.detect} onChange={(detect) => set({ detect })} />
            </details>
          </section>
          <section aria-labelledby="fields">
            <h2 id="fields">3. What Atlas needs</h2>
            <p>Decide each one. If the export does not have it, say that it is left empty.</p>
            {every.some((f) => f.optional) && (
              <label className="check">
                <input type="checkbox" checked={more} onChange={(e) => setDraft(withOptional(draft, every, e.target.checked))} />
                Some entries are not in US dollars, or are paid in another currency
              </label>
            )}
            {draft.rows && <h3>The same for every row</h3>}
            {fields.map((f) => (
              <FieldRule key={`${draft.role} ${f.name}`} field={f} label={words(f.name)} columns={columns}
                rule={f.name in draft.columns ? draft.columns[f.name]! : 'differs'} mayDiffer={draft.rows !== undefined}
                onChange={(rule) => setDraft(rule === 'differs' ? splitColumn(draft, f.name)
                  : f.name === 'type' && rule?.constant ? { ...draft, columns: withType(draft.columns, rule.constant) }
                  : shareColumn(draft, f.name, rule))} />
            ))}
            <h3>Different kinds of rows</h3>
            <p>
              Use these if the export mixes, for example, trades and payments. Each row needs a kind that fits. One that
              fits two kinds becomes two rows, such as a dividend and its tax.
            </p>
            {draft.rows?.map((kind, i) => (
              <Kind key={`${draft.role} ${removed} ${i}`} kind={kind} number={i + 1} fields={fields} columns={columns}
                onChange={(k) => set({ rows: draft.rows!.map((old, at) => (at === i ? k : old)) })}
                onRemove={() => { setRemoved(removed + 1); setDraft(removeKind(draft, i)) }} />
            ))}
            <button type="button" disabled={(draft.rows?.length ?? 0) >= 20} onClick={() => setDraft(addKind(draft))}>Add a kind of row</button>
          </section>
        </div>
      )}

      {columns && draft.role && (
        <section aria-labelledby="result">
          <h2 id="result">4. What Atlas makes of it</h2>
          {open.length > 0 && (
            <div className="notice warn">
              <p><strong>Not decided yet, and left empty below:</strong></p>
              <ul>{open.map((o, i) => <li key={i}>{o}</li>)}</ul>
            </div>
          )}
          {!current ? <p role="status">Reading the export…</p> : (
            <>
              {test.data?.problem && <p role="alert"><strong>This does not work yet.</strong> {readable(test.data.problem, draft)}.</p>}
              {test.data?.reading && <ReadRows reading={test.data.reading} label="Sample" rejected="The mapping can be saved, but not activated with this sample." />}
            </>
          )}
        </section>
      )}

      <section aria-labelledby="save">
        <h2 id="save">5. Save it as a draft</h2>
        <button type="button" className="primary" aria-describedby="save-reason" onClick={() => save.mutate()}
          disabled={waiting.length > 0 || taken || !changed || !sample || !current || test.data?.reading === undefined || save.isPending}>
          {save.isPending ? 'Saving…' : `Save version ${mapping.version}`}
        </button>
        <p id="save-reason" className="quiet">
          {waiting.length > 0 ? `Still open: ${waiting.length === 1 ? waiting[0] : `${waiting.length} points, such as ${waiting[0]}`}.`
            : !changed ? 'Nothing has changed.'
            : !sample ? 'Choose a sample first, so that the result can be seen.'
            : 'Nobody uses it until another person activates it.'}
        </p>
        {save.isError && <Failure error={save.error} safe="Save it again. That does no harm." />}
        {save.error instanceof ApiError && save.error.code === 'VERSION_TAKEN' && (
          <p><Link to={`/books/${book.id}/mappings/${draft.mapping_id}/${Math.max(1, ...versions)}`} target="_blank">Open the version that is there now</Link></p>
        )}
      </section>
    </>
  )
}

function Choice({ label, value, options, onChange }: {
  label: string
  value: string
  options: Record<string, string>
  onChange: (value: string) => void
}) {
  return (
    <label className="field">
      {label}
      <select value={value} onChange={(e) => onChange(e.target.value)}>
        {Object.entries(options).map(([v, text]) => <option key={v} value={v}>{text}</option>)}
      </select>
    </label>
  )
}

const examples = (c: SampleColumn) => c.values.slice(0, 3).join('; ') + (c.values.length > 3 ? '; …' : '')

function ExportColumns({ columns, mapping }: { columns: SampleColumn[]; mapping: Mapping }) {
  const rules = [mapping.columns, ...(mapping.rows ?? []).map((k) => k.columns)].flatMap((r) => Object.values(r))
  const used = new Set([
    ...rules.flatMap((r) => (r ? usedBy(r) : [])),
    ...(mapping.rows ?? []).flatMap((k) => [k.when.column, k.unless_zero]), mapping.format.footer?.column,
  ])
  return (
    <TableBox label="Each column and its values">
      <table>
        <thead><tr><th scope="col">Column</th><th scope="col">Used</th><th scope="col">Values in the sample</th></tr></thead>
        <tbody>
          {columns.map((c, i) => (
            <tr key={i}>
              <th scope="row">{c.name || '(no name)'}</th>
              <td>{used.has(c.name) ? 'Yes' : 'No'}</td>
              <td>{examples(c) || 'Empty'}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </TableBox>
  )
}

/** A column that the sample lacks stays visible, because the mapping still asks for it. */
function ColumnChoice({ label, value, columns, none = 'Choose', onChange }: {
  label: string
  value: string
  columns: SampleColumn[]
  none?: string
  onChange: (column: string) => void
}) {
  const names = columns.map((c) => c.name).filter(Boolean)
  return (
    <label className="field">
      {label}
      <select value={value} onChange={(e) => onChange(e.target.value)}>
        <option value="">{none}</option>
        {[...new Set(names)].map((n) => <option key={n} value={n}>{n}</option>)}
        {value && !names.includes(value) && <option value={value}>{value}, which this export lacks</option>}
      </select>
    </label>
  )
}

function Ticks({ label, values, chosen, onChange }: {
  label: string
  values: string[]
  chosen: string[]
  onChange: (chosen: string[]) => void
}) {
  return (
    <fieldset>
      <legend>{label}</legend>
      <div className="ticks">
        {values.map((v) => (
          <label className="check" key={v}>
            <input type="checkbox" checked={chosen.includes(v)}
              onChange={(e) => onChange(e.target.checked ? [...chosen, v] : chosen.filter((c) => c !== v))} />
            {v}
          </label>
        ))}
      </div>
    </fieldset>
  )
}

/** Values from the sample to tick, and others that the source may send on another day. */
function Values({ label, column, columns, chosen, onChange }: {
  label: string
  column: string
  columns: SampleColumn[]
  chosen: string[]
  onChange: (chosen: string[]) => void
}) {
  const [other, setOther] = useState('')
  const known = columns.find((c) => c.name === column)
  if (!column) return null
  const add = () => {
    if (other && !chosen.includes(other)) onChange([...chosen, other])
    setOther('')
  }
  return (
    <>
      <Ticks label={label} values={[...new Set([...(known?.values ?? []), ...chosen])]} chosen={chosen} onChange={onChange} />
      {known?.more && <p className="quiet">This column has more values than are shown.</p>}
      <div className="filters">
        <label>
          {label}: another value
          <input value={other} maxLength={200} onChange={(e) => setOther(e.target.value)}
            onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); add() } }} />
        </label>
        <button type="button" disabled={!other} onClick={add} aria-label={`${label}: add ${other || 'a value'}`}>Add</button>
      </div>
    </>
  )
}

function Footer({ draft, columns, onChange }: { draft: Mapping; columns: SampleColumn[]; onChange: (footer?: Match) => void }) {
  const footer = draft.format.footer
  return (
    <>
      <label className="check">
        <input type="checkbox" checked={footer !== undefined} onChange={(e) => onChange(e.target.checked ? { column: '', values: [] } : undefined)} />
        Some rows are totals and not entries
      </label>
      {footer && (
        <>
          <ColumnChoice label="Column that shows a total" value={footer.column} columns={columns} onChange={(column) => onChange({ column, values: [] })} />
          <Values label="A total has" column={footer.column} columns={columns} chosen={footer.values} onChange={(values) => onChange({ ...footer, values })} />
        </>
      )}
    </>
  )
}

function Kind({ kind, number, fields, columns, onChange, onRemove }: {
  kind: RowKind
  number: number
  fields: MappingField[]
  columns: SampleColumn[]
  onChange: (kind: RowKind) => void
  onRemove: () => void
}) {
  const name = `Kind ${number}`
  return (
    <section className="kind" aria-label={name}>
      <h4>{name}: {kindName(kind)}</h4>
      <ColumnChoice label={`${name}: column that tells it`} value={kind.when.column} columns={columns}
        onChange={(column) => onChange({ ...kind, when: { column, values: [] } })} />
      <Values label={`${name} has`} column={kind.when.column} columns={columns} chosen={kind.when.values}
        onChange={(values) => onChange({ ...kind, when: { ...kind.when, values } })} />
      <ColumnChoice label={`${name}: only if this amount is not zero`} none="Always" value={kind.unless_zero ?? ''} columns={columns}
        onChange={(column) => onChange({ ...kind, unless_zero: column || undefined })} />
      {fields.filter((f) => f.name in kind.columns).map((f) => (
        <FieldRule key={f.name} field={f} label={`${name}, ${words(f.name).toLowerCase()}`} columns={columns} rule={kind.columns[f.name]!} mayDiffer={false}
          onChange={(rule) => onChange({
            ...kind,
            columns: f.name === 'type' && rule !== 'differs' && rule?.constant ? withType(kind.columns, rule.constant)
              : { ...kind.columns, [f.name]: rule as Rule | null },
          })} />
      ))}
      <button type="button" onClick={onRemove}>Remove {name.toLowerCase()}</button>
    </section>
  )
}

const HELP: Record<string, string> = {
  event_id: 'The number that the source gives to the event. It has to stay the same in every export.',
  occurred_at: 'When it happened, with the time zone.',
  sequence: 'The order within the session. Only use the order of the rows if the source lists events as they happened.',
  type: 'Flow is money paid in or out by the client. Income is a dividend. Conversion is an exchange of one currency for another.',
  instrument_id: 'Atlas can look it up by the name that the export uses. Take it as it is only if the export has the IDs of Atlas. Empty for money that belongs to no instrument.',
  units: 'Negative for a sale.',
  price: 'For one unit, in the currency of the instrument. Pounds and not pence for a London share.',
  fee: 'What the trade cost, as a positive number. 0 if there was none.',
  amount: 'What was paid to the book. Negative if the book paid. Empty for a trade.',
  currency: 'The currency of every other amount in the row, such as USD.',
  other_currency: 'The other side of a conversion, or what a trade or dividend was settled in. Empty if there is none.',
  other_amount: 'What was paid to the book in the other currency. Negative if the book paid. Atlas never works it out from a rate.',
  as_of: 'The session at whose close this was true.',
  basis: 'Atlas needs cash by trade date. Say settled if the source counts a trade only once it is paid.',
}

const DATE_PATTERNS = ['yyyy-MM-dd', 'dd/MM/yyyy', 'MM/dd/yyyy', 'dd.MM.yyyy', 'dd-MMM-yyyy', 'yyyyMMdd']
const TIME_PATTERNS = ['yyyy-MM-dd HH:mm:ss', 'dd/MM/yyyy HH:mm:ss', 'MM/dd/yyyy HH:mm:ss', 'dd.MM.yyyy HH:mm:ss', "yyyy-MM-dd'T'HH:mm:ssXXX", 'yyyy-MM-dd HH:mm:ss XXX']
const ZONES = ['America/New_York', 'Europe/London', 'Europe/Berlin', 'UTC']

function FieldRule({ field, label, rule, columns, mayDiffer, onChange }: {
  field: MappingField
  label: string
  rule: Rule | null | 'differs'
  columns: SampleColumn[]
  mayDiffer: boolean
  onChange: (rule: Rule | null | 'differs') => void
}) {
  const lists = useId()
  const how = rule === 'differs' ? 'differs' : !rule ? '' : rule.constant === '' ? 'empty' : rule.constant !== undefined ? 'constant'
    : rule.row_order ? 'order' : rule.derived ? 'derived' : rule.identifier ? 'lookup' : 'column'
  const [typing, setTyping] = useState(false) // A constant that is still empty is not the same as leaving it empty.
  const shown = typing && (how === 'empty' || how === '') ? 'constant' : how
  const dated = field.kind === 'DATE' || field.kind === 'TIME'
  const r = rule === 'differs' || !rule ? {} : rule
  const from = columnsOf(r)
  const sampled = columns.find((c) => c.name === from[0])
  const edit = (part: Partial<Rule>) => onChange({ ...r, ...part })
  return (
    <fieldset className="rule">
      <legend>{label}</legend>
      {how !== 'differs' && HELP[field.name] && <p className="quiet">{HELP[field.name]}</p>}
      <div className="statement">
        <label className="field">
          {label}: how
          <select value={shown} onChange={(e) => {
            const next = e.target.value
            setTyping(next === 'constant')
            onChange(next === 'differs' ? 'differs' : next === 'column' ? { from: '' } : next === 'lookup' ? { identifier: 'ISIN', from: '' } : next === 'empty' ? { constant: '' }
              : next === 'order' ? { row_order: 'AS_LISTED' } : next === 'derived' ? { derived: true } : null)
          }}>
            <option value="">Not decided</option>
            {field.name === 'instrument_id' && <option value="lookup">Looked up by its name in the export</option>}
            <option value="column">{field.name === 'instrument_id' ? 'Taken as it is' : 'From the export'}</option>
            {!dated && <option value="constant">Always the same</option>}
            {field.kind === 'SEQUENCE' && <option value="order">The order of the rows</option>}
            {field.kind === 'EVENT_ID' && <option value="derived">Made from the content of the row</option>}
            <option value="empty">Left empty</option>
            {(mayDiffer || how === 'differs') && <option value="differs">Depends on the kind of row</option>}
          </select>
        </label>
        {shown === 'constant' && (field.choices.length > 0 ? (
          <label className="field">
            {label}: value
            <select value={r.constant ?? ''} onChange={(e) => onChange(e.target.value ? { constant: e.target.value } : null)}>
              <option value="">Choose</option>
              {field.choices.map((c) => <option key={c} value={c}>{words(c)}</option>)}
            </select>
          </label>
        ) : (
          <label className="field">
            {label}: value
            <input maxLength={200} value={r.constant ?? ''} onChange={(e) => onChange(e.target.value ? { constant: e.target.value } : null)} />
          </label>
        ))}
        {shown === 'lookup' && (
          <Choice label={`${label}: kind of name`} value={r.identifier!} options={SCHEMES}
            onChange={(s) => onChange({ identifier: s as Scheme, from: r.from, ...(s === 'TICKER' ? { venue: { constant: '' } } : {}) })} />
        )}
        {(shown === 'column' || shown === 'lookup') && (
          <ColumnChoice label={`${label}: column`} value={from[0] ?? ''} columns={columns}
            onChange={(c) => edit({ from: from[1] ? [c, from[1]] : c })} />
        )}
        {shown === 'column' && field.kind === 'TIME' && (
          <ColumnChoice label={`${label}: and column`} none="None" value={from[1] ?? ''} columns={columns}
            onChange={(c) => edit({ from: c ? [from[0] ?? '', c] : from[0] ?? '' })} />
        )}
        {shown === 'column' && dated && (
          <label className="field">
            {label}: written as
            <input list={`${lists}-patterns`} maxLength={40} value={r.pattern ?? ''}
              onChange={(e) => edit({ pattern: e.target.value || undefined, zone: e.target.value.includes('X') ? undefined : r.zone })} />
            <datalist id={`${lists}-patterns`}>{(field.kind === 'DATE' ? DATE_PATTERNS : TIME_PATTERNS).map((p) => <option key={p} value={p} />)}</datalist>
          </label>
        )}
        {shown === 'column' && field.kind === 'TIME' && !r.pattern?.includes('X') && (
          <label className="field">
            {label}: time zone
            <input list={`${lists}-zones`} value={r.zone ?? ''} onChange={(e) => edit({ zone: e.target.value || undefined })} />
            <datalist id={`${lists}-zones`}>{ZONES.map((z) => <option key={z} value={z} />)}</datalist>
          </label>
        )}
        {shown === 'column' && field.kind === 'NUMBER' && (
          <label className="field">
            {label}: sign
            <select value={r.sign ?? (r.sign_from === undefined ? '' : 'FROM')}
              onChange={(e) => onChange({
                from: r.from, ...(e.target.value === 'NEGATIVE' ? { sign: 'NEGATIVE' as const } : e.target.value ? { sign_from: '', positive: [], negative: [] } : {}),
              })}>
              <option value="">As in the export</option>
              <option value="NEGATIVE">Always negative</option>
              <option value="FROM">Another column says it</option>
            </select>
          </label>
        )}
        {(shown === 'column' && field.kind === 'EVENT_ID' || shown === 'derived') && (
          <label className="field">
            {label}: ending, if one row makes two events
            <input placeholder="-tax" maxLength={21} value={r.suffix ?? ''} onChange={(e) => edit({ suffix: e.target.value || undefined })} />
          </label>
        )}
      </div>
      {shown === 'lookup' && r.venue && <Venue label={label} rule={r.venue} columns={columns} onChange={(venue) => edit({ venue })} />}
      {(shown === 'column' || shown === 'lookup') && sampled && <p className="quiet">In the sample: {examples(sampled) || 'always empty'}</p>}
      {shown === 'column' && dated && sampled && (
        <p className="quiet">Day is d, month is M and year is y. {field.kind === 'TIME' && 'Hour is H, minute is m, second is s, and XXX is an offset such as +01:00. '}If a date can be read in two ways, ask the source.</p>
      )}
      {r.sign_from !== undefined && (
        <>
          <ColumnChoice label={`${label}: column with the sign`} value={r.sign_from} columns={columns} onChange={(c) => edit({ sign_from: c, positive: [], negative: [] })} />
          <Values label={`${label} is positive for`} column={r.sign_from} columns={columns} chosen={r.positive ?? []} onChange={(positive) => edit({ positive })} />
          <Values label={`${label} is negative for`} column={r.sign_from} columns={columns} chosen={r.negative ?? []} onChange={(negative) => edit({ negative })} />
        </>
      )}
      {shown === 'column' && (field.kind === 'TEXT' || field.kind === 'SEQUENCE') && (
        <Translate label={label} field={field} rule={r} column={sampled} onChange={(values) => edit({ values })} />
      )}
    </fieldset>
  )
}

const VENUE: MappingField = { name: 'venue', kind: 'TEXT', choices: [], optional: false }

/** Two companies may have the same ticker at different exchanges. */
function Venue({ label, rule, columns, onChange }: { label: string; rule: Rule; columns: SampleColumn[]; onChange: (rule: Rule) => void }) {
  const column = rule.constant === undefined ? columnsOf(rule)[0] ?? '' : undefined
  return (
    <>
      <div className="statement">
        <Choice label={`${label}: exchange`} value={column === undefined ? 'same' : 'column'}
          options={{ same: 'Always the same', column: 'From the export' }}
          onChange={(how) => onChange(how === 'same' ? { constant: '' } : { from: '' })} />
        {column === undefined ? (
          <label className="field">
            {label}: market code, such as XNAS
            <input maxLength={4} value={rule.constant} onChange={(e) => onChange({ constant: e.target.value.toUpperCase() })} />
          </label>
        ) : <ColumnChoice label={`${label}: column with the exchange`} value={column} columns={columns} onChange={(from) => onChange({ from })} />}
      </div>
      {column && <Translate label={`${label}, exchange`} field={VENUE} rule={rule} column={columns.find((c) => c.name === column)} onChange={(values) => onChange({ ...rule, values })} />}
    </>
  )
}

function Translate({ label, field, rule, column, onChange }: {
  label: string
  field: MappingField
  rule: Rule
  column?: SampleColumn
  onChange: (values?: Record<string, string>) => void
}) {
  const [other, setOther] = useState('')
  const values = rule.values
  const all = [...new Set([...(column?.values ?? []), ...Object.keys(values ?? {})])]
  const put = (from: string, to: string) => {
    const { [from]: _, ...rest } = values ?? {}
    onChange(to ? { ...rest, [from]: to } : rest)
  }
  return (
    <>
      <label className="check">
        <input type="checkbox" checked={values !== undefined} onChange={(e) => onChange(e.target.checked ? {} : undefined)} />
        {label}: the values mean something else in Atlas
      </label>
      {values && (
        <div className="statement">
          {all.map((v) => (
            <label className="field" key={v}>
              {label}: {v} means
              {field.choices.length > 0 ? (
                <select value={values[v] ?? ''} onChange={(e) => put(v, e.target.value)}>
                  <option value="">Not decided, rows are rejected</option>
                  {field.choices.map((c) => <option key={c} value={c}>{words(c)}</option>)}
                </select>
              ) : <input maxLength={200} value={values[v] ?? ''} onChange={(e) => put(v, e.target.value)} />}
            </label>
          ))}
          <label className="field">
            {label}: another value of the export
            <input value={other} maxLength={200} onChange={(e) => setOther(e.target.value)} />
          </label>
          <button type="button" disabled={!other || all.includes(other)} onClick={() => { onChange({ ...values, [other]: field.choices[0] ?? other }); setOther('') }}>Add value</button>
        </div>
      )}
    </>
  )
}
