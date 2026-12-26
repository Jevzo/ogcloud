import type { LoadPointView } from "@ogcloud/api-client";
import type { KpiDelta } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { useFormat } from "./format.ts";
import { HOUR_MS } from "./timing.ts";

// The controller samples once a minute (D-0213); a sample this close to an hour ago stands for it.
const TOLERANCE_MS = 5 * 60_000;

/** The sample taken an hour before `now`, or none while the history is younger than that. */
function sampleHourAgo(
  points: readonly LoadPointView[],
  now: number,
): LoadPointView | undefined {
  const target = now - HOUR_MS;
  let nearest: LoadPointView | undefined;
  let gap = Number.POSITIVE_INFINITY;
  for (const point of points) {
    const distance = Math.abs(new Date(point.at).getTime() - target);
    if (distance < gap) {
      nearest = point;
      gap = distance;
    }
  }
  return gap <= TOLERANCE_MS ? nearest : undefined;
}

/** What a tile says a number changed by since an hour ago; nothing while `points` does not reach back that far. */
export function useHourlyChange(points: readonly LoadPointView[]) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const hourAgo = sampleHourAgo(points, Date.now());
  return (
    now: number,
    then: (point: LoadPointView) => number,
    { moreIsGood = false }: { moreIsGood?: boolean } = {},
  ): KpiDelta | undefined => {
    if (hourAgo === undefined) return undefined;
    const change = now - then(hourAgo);
    return {
      change: format.signed(change),
      basis: t("overview.kpi.basis"),
      trend: change > 0 ? "up" : change < 0 ? "down" : "flat",
      ...(moreIsGood && change !== 0 ? { good: change > 0 } : {}),
    };
  };
}
