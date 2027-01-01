import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { api, ApiError, type MappingVersion } from '../api/client'
import { useBook } from '../App'
import { utc, words } from '../format'
import { parse, sentences } from '../mapping'
import { keys, useSubject } from '../session'
import { Answer, Fact, Failure, PageTitle, TableBox } from '../ui'
import { ReadRows } from './FileReading'
import { MappingState, MAY_NOT_CHANGE, useMappings } from './MappingsPage'

export function useMapping(name: string, version: string, enabled = true) {
  const book = useBook()
  const subject = useSubject()
  return useQuery({
    queryKey: [...keys.book(subject, book.id), 'mapping', name, version],
    queryFn: ({ signal }) => api.mapping(book.id, name, version, signal),
    enabled,
  })
}

/** One version in sentences, for the person who has to agree to it. */
export function MappingPage() {
  const book = useBook()
  const { name = '', version = '' } = useParams()
  const stored = useMapping(name, version)
  const all = useMappings()
  const used = all.data?.items.find((m) => m.name === name && m.active)
  const before = useMapping(name, used?.version ?? '', used !== undefined && used.version !== version)
  const saidBefore = before.data && new Map(sentences(parse(before.data.definition)))
  return (
    <>
      <PageTitle>{`${name}, version ${version}`}</PageTitle>
      <Answer query={stored} what="this mapping">
        {({ version: m, definition, mayChange }) => (
          <>
            <dl className="identity">
              <Fact name="State"><MappingState mapping={m} /></Fact>
              <Fact name="Input">{words(m.role)}</Fact>
              <Fact name="Source">{m.source}</Fact>
              <Fact name="Written">{utc(m.editedAt)} by {m.editedBy}</Fact>
              {m.activatedAt && <Fact name="Activated">{utc(m.activatedAt)} by {m.activatedBy}</Fact>}
            </dl>
            {m.evidence && <><h2>Evidence</h2><p className="prose">{m.evidence}</p></>}
            <h2>What it says</h2>
            <TableBox label="What the mapping says">
              <table>
                <thead>
                  <tr>
                    <th scope="col">Part</th>
                    <th scope="col">Rule</th>
                    {saidBefore && <th scope="col">In version {used?.version}, which is in use</th>}
                  </tr>
                </thead>
                <tbody>
                  {sentences(parse(definition)).map(([what, says]) => (
                    <tr key={what} className={saidBefore && saidBefore.get(what) !== says ? 'selected' : undefined}>
                      <th scope="row" className="wraps">{what}</th>
                      <td className="wraps">{says}</td>
                      {saidBefore && <td>{saidBefore.get(what) === says ? 'The same' : saidBefore.get(what) ?? 'Not there'}</td>}
                    </tr>
                  ))}
                  {saidBefore && [...saidBefore].filter(([what]) => !sentences(parse(definition)).some(([w]) => w === what)).map(([what, says]) => (
                    <tr key={what} className="selected">
                      <th scope="row" className="wraps">{what}</th>
                      <td>Not there any more</td>
                      <td>{says}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </TableBox>
            <details><summary>As a file</summary><pre className="code" tabIndex={0}>{definition}</pre></details>
            {mayChange
              ? <p><Link className="button" to="change">Change it in a new version</Link></p>
              : <p className="notice">{MAY_NOT_CHANGE}</p>}
            {mayChange && !m.active && (
              <Answer query={all} what="the version in use">
                {() => <Activate key={used?.version} mapping={m} definition={definition} used={used?.version} />}
              </Answer>
            )}
          </>
        )}
      </Answer>
      <p><Link to={`/books/${book.id}/mappings`}>All mappings</Link></p>
    </>
  )
}

function Activate({ mapping, definition, used }: { mapping: MappingVersion; definition: string; used?: string }) {
  const book = useBook()
  const subject = useSubject()
  const client = useQueryClient()
  const [sample, setSample] = useState<File>()
  const [evidence, setEvidence] = useState('')
  const test = useMutation({
    mutationFn: (file: File) => api.testMapping(book.id, file, definition, AbortSignal.timeout(60_000)),
  })
  const again = () => client.invalidateQueries({ queryKey: keys.book(subject, book.id) })
  const activate = useMutation({
    mutationFn: () => api.activateMapping(book.id, mapping, used, sample!, evidence),
    onSuccess: again,
    onError: (e) => e instanceof ApiError && e.code === 'MAPPING_CHANGED' && void again(),
  })
  const reading = test.data?.reading
  const reads = reading !== undefined && reading.rowsRejected === 0 && reading.rowsMade > 0
  return (
    <section aria-labelledby="activate">
      <h2 id="activate">Activate it</h2>
      {mapping.editedBy.toLowerCase() === subject.toLowerCase() ? (
        <p>You wrote this version, so somebody else has to activate it.</p>
      ) : (
        <form onSubmit={(e) => { e.preventDefault(); activate.mutate() }}>
          <p>
            Read it with an export that the source has authorised, and compare the rows. The file is not stored. Its name
            and checksum are.
          </p>
          <label className="field">
            Sample export
            <input type="file" disabled={activate.isPending}
              onChange={(e) => {
                const file = e.target.files?.[0]
                test.reset()
                activate.reset()
                setSample(file)
                if (file) test.mutate(file)
              }} />
          </label>
          {test.isPending && <p role="status">Reading the sample…</p>}
          {test.isError && <Failure error={test.error} />}
          {test.data?.problem && <p role="alert"><strong>This export cannot be read.</strong> {test.data.problem}.</p>}
          {reading && <ReadRows reading={reading} label="Sample" rejected="The mapping cannot be activated with this sample." />}
          <label className="field">
            Evidence
            <textarea rows={3} maxLength={3500} value={evidence} aria-describedby="evidence-help" onChange={(e) => setEvidence(e.target.value)} />
          </label>
          <p id="evidence-help" className="quiet">
            Who authorised the sample, and where its columns, time zone, signs and fees are written down.
          </p>
          <p>{used ? `Version ${used} is in use and will be replaced. Files that wait in a session have to be added again.` : 'No version of this mapping is in use yet.'}</p>
          <button type="submit" className="primary" disabled={!reads || !evidence.trim() || activate.isPending}>
            {activate.isPending ? 'Activating…' : `Activate version ${mapping.version}`}
          </button>
          {activate.isError && <Failure error={activate.error} safe="Load this page again to see whether it is in use." />}
        </form>
      )}
    </section>
  )
}
