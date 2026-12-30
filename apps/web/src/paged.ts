import type { Press } from "@ogcloud/ui";
import { useInfiniteQuery } from "@tanstack/react-query";

/** The API's largest page (D-0101); lists load more as the reader asks. */
export const PAGE_SIZE = 200;

interface Page<T> {
  items: T[];
  nextCursor?: string | null;
}

interface PagedOptions<T> {
  /** How often to read again, by what is loaded if a function is given. */
  refetchInterval?: number | ((items: readonly T[]) => number);
  enabled?: boolean;
}

/**
 * A cursor-paged list, its pages joined; `loadMore` fetches the next page while there is one. Reading again takes every
 * loaded page, so neither the timer nor coming back to the tab does it for a list read further than its first; only an
 * event or a change that concerns the list does.
 */
export function usePaged<T>(
  queryKey: readonly unknown[],
  fetchPage: (page: {
    limit: number;
    cursor?: string;
  }) => Promise<{ data: Page<T> }>,
  { refetchInterval, enabled = true }: PagedOptions<T> = {},
): Loaded<T> {
  const query = useInfiniteQuery({
    // The path stays first, so invalidatePaths reaches the pages too; the marker keeps them apart from plain reads.
    queryKey: [...queryKey, "paged"],
    queryFn: async ({ pageParam }) => {
      const answer = await fetchPage({
        limit: PAGE_SIZE,
        ...(pageParam === undefined ? {} : { cursor: pageParam }),
      });
      return answer.data;
    },
    initialPageParam: undefined as string | undefined,
    enabled,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
    refetchInterval: ({ state: { data, error, fetchMeta } }) => {
      const pages = data?.pages ?? [];
      // A next page that did not come counts as asked for: reading again would take away why.
      const wantsMore = error !== null && fetchMeta?.fetchMore !== undefined;
      if (refetchInterval === undefined || pages.length > 1 || wantsMore)
        return false;
      return typeof refetchInterval === "number"
        ? refetchInterval
        : refetchInterval(pages.flatMap((page) => page.items));
    },
    refetchOnWindowFocus: ({ state: { data } }) =>
      (data?.pages.length ?? 0) <= 1,
  });
  return {
    items: query.data?.pages.flatMap((page) => page.items) ?? [],
    pending: query.isPending,
    error: query.error,
    hasMore: query.hasNextPage,
    loadingMore: query.isFetchingNextPage,
    moreError: query.isFetchNextPageError ? query.error : null,
    loadMore: () => void query.fetchNextPage(),
    refetch: () => query.refetch(),
  };
}

/** A list as its page shows it, read page by page or in full. */
export interface Loaded<T> {
  items: readonly T[];
  pending: boolean;
  error: unknown;
  refetch: Press;
  hasMore: boolean;
  loadingMore: boolean;
  /** Why the next page did not come, or null. */
  moreError: unknown;
  loadMore: () => void;
}

interface FullQuery<T> {
  data: { data: readonly T[] } | undefined;
  isPending: boolean;
  error: unknown;
  refetch: Press;
}

/** A list the API answers in one piece; with `items` where the page sorts, narrows or joins it itself. */
export function inFull<T>(query: FullQuery<T>): Loaded<T>;
export function inFull<T>(
  query: Omit<FullQuery<unknown>, "data">,
  items: readonly T[],
): Loaded<T>;
export function inFull(
  query: Omit<FullQuery<unknown>, "data"> & Partial<FullQuery<unknown>>,
  items: readonly unknown[] = query.data?.data ?? [],
): Loaded<unknown> {
  const { isPending, error, refetch } = query;
  return {
    items,
    pending: isPending,
    error,
    refetch,
    hasMore: false,
    loadingMore: false,
    moreError: null,
    loadMore: () => undefined,
  };
}
