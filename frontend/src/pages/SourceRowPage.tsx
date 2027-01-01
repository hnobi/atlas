import { useQuery } from '@tanstack/react-query'
import { Link, useSearchParams } from 'react-router'
import { api, type NamedValue } from '../api/client'
import { words } from '../format'
import { Answer, PageTitle, TableBox } from '../ui'
import { useRun } from './RunLayout'

/** The last step back from a figure: one row as Atlas used it, and the row of the export it was made from. */
export function SourceRowPage() {
  const { book, run, scope } = useRun()
  const [params] = useSearchParams()
  const file = params.get('file') ?? ''
  const row = Number(params.get('row'))
  const source = useQuery({
    queryKey: [...scope, 'source-row', file, row],
    queryFn: ({ signal }) => api.sourceRow(book.id, run.id, file, row, signal),
    staleTime: Infinity, // What a run used never changes.
  })
  return (
    <>
      <PageTitle>{`${file} row ${row}`}</PageTitle>
      <Answer query={source} what="the row">
        {(data) => (
          <>
            <p>
              {words(data.role)} of {data.session}, from {data.producingSystem}.{' '}
              {data.original
                ? `Atlas made this row from an export with the mapping ${data.original.mapping}.`
                : 'The file arrived with these columns, so this is the row as it was sent.'}
            </p>
            {data.original && (
              <Values title={`As it was sent: ${data.original.file ?? 'the export'}, line ${data.original.line}`} of={data.original.values} />
            )}
            <Values title="As Atlas used it" of={data.values} />
          </>
        )}
      </Answer>
      <p><Link to="..">Back to the run</Link></p>
    </>
  )
}

function Values({ title, of }: { title: string; of: NamedValue[] }) {
  return (
    <>
      <h2>{title}</h2>
      <TableBox label={title}>
        <table>
          <thead>
            <tr><th scope="col">Column</th><th scope="col">Value</th></tr>
          </thead>
          <tbody>
            {of.map((v, i) => (
              <tr key={i}><th scope="row">{v.column}</th><td>{v.value || <span className="quiet">Empty</span>}</td></tr>
            ))}
          </tbody>
        </table>
      </TableBox>
    </>
  )
}
