import { useInfiniteQuery } from '@tanstack/react-query'
import { Failure } from '../ui'

interface Page<T> {
  items: T[]
  nextCursor?: string
}

/** A long list of a finished run, one page at a time. It never changes. */
export function usePages<T>(
  queryKey: unknown[],
  load: (cursor: string | undefined, signal: AbortSignal) => Promise<Page<T>>,
) {
  const pages = useInfiniteQuery({
    queryKey,
    queryFn: ({ pageParam, signal }) => load(pageParam, signal),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor,
    staleTime: Infinity,
  })
  const more = {
    exists: pages.hasNextPage,
    loading: pages.isFetchingNextPage,
    load: () => void pages.fetchNextPage(),
    error: pages.error,
    retry: () => void (pages.isFetchNextPageError ? pages.fetchNextPage() : pages.refetch()),
  }
  return { rows: pages.data?.pages.flatMap((p) => p.items), more }
}

/** The button for the next page, or why a page did not arrive. The rows already shown stay. */
export function More({ more, what }: { more: ReturnType<typeof usePages>['more']; what: string }) {
  if (more.error) return <Failure error={more.error} onRetry={more.retry} />
  if (!more.exists) return null
  return (
    <button type="button" onClick={more.load} disabled={more.loading}>
      Show more {what}
    </button>
  )
}
