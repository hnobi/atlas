import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { api, type MappingVersion } from '../api/client'
import { useBook } from '../App'
import { utc, words } from '../format'
import { keys, useSubject } from '../session'
import { Answer, Badge, PageTitle, TableBox } from '../ui'

export function useMappings() {
  const book = useBook()
  const subject = useSubject()
  return useQuery({
    queryKey: [...keys.book(subject, book.id), 'mappings'],
    queryFn: ({ signal }) => api.mappings(book.id, signal),
    enabled: book.roles.includes('OPERATIONS'),
  })
}

export const MAY_NOT_CHANGE = 'Mappings are for every book of the organisation. Changing them needs the Operations role on all of them.'

export function MappingState({ mapping }: { mapping: MappingVersion }) {
  if (mapping.active) return <Badge text="In use" tone="good" />
  return mapping.activatedBy ? <Badge text="Replaced" tone="plain" /> : <Badge text="Draft" tone="warn" />
}

/** Every version of every mapping, and where a new one starts. */
export function MappingsPage() {
  const book = useBook()
  const mappings = useMappings()
  if (!book.roles.includes('OPERATIONS')) {
    return (
      <>
        <PageTitle>Mappings</PageTitle>
        <p>Mappings need the Operations role on this book.</p>
      </>
    )
  }
  return (
    <>
      <PageTitle>Mappings</PageTitle>
      <p>
        A mapping says how to read one kind of export, so that it can be loaded as it was downloaded. One person writes
        it, and another compares it with a sample and activates it.
      </p>
      <Answer query={mappings} what="the mappings">
        {(data) => (
          <>
            {!data.mayChange ? <p className="notice">{MAY_NOT_CHANGE}</p>
              : data.sources.length === 0 ? <p className="notice">An administrator has to register a source before it can have a mapping.</p>
              : <p><Link className="button" to="new">Write a mapping</Link></p>}
            {data.items.length === 0 ? <p>There is no mapping yet. Files need the columns of Atlas.</p> : (
              <TableBox label="Mappings">
                <table>
                  <thead>
                    <tr>
                      <th scope="col">Mapping</th>
                      <th scope="col">State</th>
                      <th scope="col">Input</th>
                      <th scope="col">Source</th>
                      <th scope="col">Written</th>
                      <th scope="col">Activated</th>
                    </tr>
                  </thead>
                  <tbody>
                    {data.items.map((m) => (
                      <tr key={`${m.name}/${m.version}`}>
                        <th scope="row"><Link to={`${m.name}/${m.version}`}>{m.name}, version {m.version}</Link></th>
                        <td><MappingState mapping={m} /></td>
                        <td>{words(m.role)}</td>
                        <td>{m.source}</td>
                        <td>{utc(m.editedAt)} by {m.editedBy}</td>
                        <td>{m.activatedAt ? `${utc(m.activatedAt)} by ${m.activatedBy}` : '–'}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </TableBox>
            )}
          </>
        )}
      </Answer>
    </>
  )
}
