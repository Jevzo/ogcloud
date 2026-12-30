import {
  getLogAuditQueryKey,
  getOverviewHistoryQueryKey,
} from "@ogcloud/api-client/react";
import type { Query, QueryClient, UseQueryResult } from "@tanstack/react-query";

// The controller samples it once a minute, and its readers follow on a timer: no change makes it stale sooner.
const [SAMPLED] = getOverviewHistoryQueryKey();

function isUnder(paths: readonly string[]): (query: Query) => boolean {
  return ({ queryKey: [path] }) =>
    path !== SAMPLED && paths.some((prefix) => String(path).startsWith(prefix));
}

/** Marks every cached read under these API paths stale, after a change or a live event (D-0105). */
export function invalidatePaths(
  client: QueryClient,
  paths: readonly string[],
): Promise<void> {
  return client.invalidateQueries({ predicate: isUnder(paths) });
}

/** Whether a read is on its first try; another one after a failure is not worth waiting for. */
export function isFirstTry({
  isLoading,
  failureCount,
}: Pick<UseQueryResult, "isLoading" | "failureCount">): boolean {
  return isLoading && failureCount === 0;
}

/** Every change goes into the audit log, so what shows that is read again after one. */
export function refreshAudit(client: QueryClient): void {
  void invalidatePaths(client, [getLogAuditQueryKey()[0]]);
}

/**
 * Marks paths stale at most once per `pauseMs`, whatever the events' pace, the last one included. Invalidating a read
 * under way would start it over, so during a burst no answer would ever show: such paths wait for the next turn.
 */
export function gatherStale(
  client: QueryClient,
  pauseMs: number,
): { add: (paths: readonly string[]) => void; stop: () => void } {
  let waiting = new Set<string>();
  let timer: ReturnType<typeof setTimeout> | undefined;
  const flush = () => {
    const busy = [...waiting].filter(
      (path) => client.isFetching({ predicate: isUnder([path]) }) > 0,
    );
    const idle = [...waiting].filter((path) => !busy.includes(path));
    waiting = new Set(busy);
    timer = setTimeout(() => {
      timer = undefined;
      if (waiting.size > 0) flush();
    }, pauseMs);
    if (idle.length > 0) void invalidatePaths(client, idle);
  };
  return {
    add: (paths) => {
      for (const path of paths) waiting.add(path);
      if (timer === undefined) flush();
    },
    stop: () => clearTimeout(timer),
  };
}
