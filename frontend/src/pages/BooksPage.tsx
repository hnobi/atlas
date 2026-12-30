import { Link } from 'react-router'
import type { Book } from '../api/client'
import { useBooks } from '../App'
import type { Tone } from '../format'
import { useSubject } from '../session'
import { Badge, Failure, Loading, PageTitle, TableBox } from '../ui'

export function BooksPage() {
  const books = useBooks()
  return (
    <>
      <PageTitle>Books</PageTitle>
      {books.isError && <Failure error={books.error} onRetry={() => void books.refetch()} />}
      {!books.data ? (
        !books.isError && <Loading what="your books" />
      ) : books.data.items.length === 0 ? (
        <NoBooks />
      ) : (
        <TableBox label="Books">
          <table>
            <caption>Books that need someone come first.</caption>
            <thead>
              <tr>
                <th scope="col">Book</th>
                <th scope="col">To do</th>
                <th scope="col">Organisation</th>
                <th scope="col">Last ready session</th>
                <th scope="col">Latest session</th>
              </tr>
            </thead>
            <tbody>
              {books.data.items.map((b) => (
                <tr key={b.id}>
                  <th scope="row">
                    <Link to={`/books/${b.id}/runs`}>{b.name}</Link>
                  </th>
                  <td className="badges">
                    {todo(b).map((t) => (
                      <Badge key={t.text} {...t} />
                    ))}
                  </td>
                  <td>{b.organisation}</td>
                  <td>{b.status ? (b.status.lastReadySession ?? 'None') : '–'}</td>
                  <td>{b.status ? (b.status.latestSession ?? 'None') : '–'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </TableBox>
      )}
    </>
  )
}

export function todo(book: Book): { text: string; tone: Tone }[] {
  const s = book.status
  if (!s) return [{ text: 'Published reports only', tone: 'plain' }]
  const items: { text: string; tone: Tone }[] = []
  if (s.attention > 0) items.push({ text: `${count(s.attention, 'run')} to resolve`, tone: 'bad' })
  if (s.alerts > 0) items.push({ text: count(s.alerts, 'alert'), tone: 'bad' })
  if (s.missingSessions > 0) items.push({ text: `${count(s.missingSessions, 'session')} missing`, tone: 'bad' })
  if (s.waitingImports > 0) items.push({ text: `${count(s.waitingImports, 'import')} to calculate`, tone: 'warn' })
  if (items.length > 0) return items
  return [{ text: s.latestSession ? 'Nothing open' : 'No runs yet', tone: 'plain' }]
}

const count = (n: number, noun: string) => `${n} ${noun}${n === 1 ? '' : 's'}`

function NoBooks() {
  const subject = useSubject()
  return (
    <p>
      You do not have access to any book yet. Ask your access administrator, and give them this subject:{' '}
      <code>{subject}</code>
    </p>
  )
}
