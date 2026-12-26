import type { ScalingLogView } from "@ogcloud/api-client";
import {
  getLogScalingQueryKey,
  useLogScalingHook,
} from "@ogcloud/api-client/react";
import { columnsFor, DataTable, EmptyState, FilterBar } from "@ogcloud/ui";
import { TrendingUp } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { agoColumn } from "../../columns.tsx";
import { loadFailure } from "../../errors.ts";
import { useListFilters } from "../../list-filters.ts";
import { ListCard } from "../../list-page.tsx";
import { LoadMore } from "../../load-more.tsx";
import { usePaged } from "../../paged.ts";
import { placeholderScaling } from "../../placeholders.ts";
import { ALL_GROUPS, GroupFilter } from "../groups/group-filter.tsx";
import { useGroupIds } from "../groups/group-ids.ts";
import { GroupLink } from "../groups/group-status.tsx";

export const SCALING_FILTERS = { rest: { group: ALL_GROUPS } };

const columns = columnsFor<ScalingLogView>();

/** The autoscaler's decisions, newest first, for every group or one. */
export function ScalingTab() {
  const { t } = useTranslation("web");
  const fetchScaling = useLogScalingHook();
  const groupIds = useGroupIds();
  const { filters, set, active, clear } = useListFilters(SCALING_FILTERS);
  const { group } = filters;
  const params = group === ALL_GROUPS ? {} : { groupId: group };
  const scaling = usePaged(getLogScalingQueryKey(params), (page) =>
    fetchScaling({ ...params, ...page }),
  );

  const scalingColumns = useMemo(
    () =>
      columns.columns([
        agoColumn(
          columns,
          "occurredAt",
          t("activity.audit.when"),
          (entry) => entry.occurredAt,
        ),
        columns.accessor(
          (entry) =>
            t(`overview.scaling.actions.${entry.action}`, {
              group: entry.groupId,
            }),
          {
            id: "decision",
            header: () => t("activity.scaling.decision"),
          },
        ),
        columns.accessor("reason", {
          header: () => t("activity.scaling.reason"),
          cell: (cell) => (
            <span className="text-text-2">
              {t(`overview.scaling.reasons.${cell.getValue()}`)}
            </span>
          ),
        }),
        columns.accessor("groupId", {
          header: () => t("groups.columns.group"),
          cell: (cell) => <GroupLink id={cell.getValue()} />,
        }),
      ]),
    [t],
  );

  return (
    <div className="flex min-h-0 flex-col gap-6">
      <FilterBar onClear={active ? clear : undefined}>
        <GroupFilter
          groupIds={groupIds}
          value={group}
          onValueChange={(next) => set("group", next)}
        />
      </FilterBar>
      <ListCard>
        <DataTable
          label={t("activity.tabs.scaling")}
          data={scaling.items}
          failure={loadFailure(scaling, t)}
          columns={scalingColumns}
          getRowId={(entry) => entry.id}
          placeholder={placeholderScaling}
          loading={scaling.pending}
          partial={scaling.hasMore}
          fills
          empty={
            <EmptyState
              icon={TrendingUp}
              title={t(
                active ? "activity.scaling.noMatch" : "overview.scaling.empty",
              )}
              description={t("activity.scaling.emptyDescription")}
            />
          }
        />
        <LoadMore paged={scaling} />
      </ListCard>
    </div>
  );
}
