import type { PermissionGroupView, RankDisplayView } from "@ogcloud/api-client";
import { usePermissionGroupList } from "@ogcloud/api-client/react";
import { useMemo } from "react";
import { useCan } from "../../permissions.ts";

// Ranks change rarely; one list serves every row.
const RANKS_STALE_MS = 60_000;

/** Heaviest first, as the game ranks them. */
export const byWeight = (a: PermissionGroupView, b: PermissionGroupView) =>
  b.settings.weight - a.settings.weight;

/** Every rank, heaviest first; none for a role that may not see them, or while they load. */
export function useRanks(): readonly PermissionGroupView[] {
  const ranks = usePermissionGroupList({
    query: { enabled: useCan("permissions:read"), staleTime: RANKS_STALE_MS },
  }).data?.data;
  return useMemo(() => (ranks ?? []).toSorted(byWeight), [ranks]);
}

/**
 * What a rank is called and how it looks in game. A role that may not see ranks gets its id for a name and no look
 * (D-0378).
 */
export function useRank(id: string): {
  name: string;
  display: RankDisplayView | undefined;
} {
  const settings = useRanks().find((rank) => rank.id === id)?.settings;
  return { name: settings?.name ?? id, display: settings?.display };
}
