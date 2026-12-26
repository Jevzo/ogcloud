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
import { ListCard } from "../../list-page.tsx";
import { LoadMore } from "../../load-more.tsx";
import { PAGE_SIZE, usePaged } from "../../paged.ts";
import { placeholderScaling } from "../../placeholders.ts";
import { ALL_GROUPS, useGroupFilter } from "../groups/group-filter.tsx";
import { useGroupIds } from "../groups/group-ids.ts";
import { GroupLink } from "../groups/group-status.tsx";

const columns = columnsFor<ScalingLogView>();

/** The autoscaler's decisions, newest first, for every group or one. */
export function ScalingTab() {
  const { t } = useTranslation("web");
  const fetchScaling = useLogScalingHook();
  const groupIds = useGroupIds();
  const groupFilter = useGroupFilter(groupIds);
  const { group } = groupFilter;
  const params = group === ALL_GROUPS ? {} : { groupId: group };
  const scaling = usePaged(
    getLogScalingQueryKey(params),
    async (cursor) =>
      (
        await fetchScaling({
          ...params,
          limit: PAGE_SIZE,
          ...(cursor === undefined ? {} : { cursor }),
        })
      ).data,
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
      <FilterBar onClear={groupFilter.active ? groupFilter.clear : undefined}>
        {groupFilter.control}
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
          fills
          empty={
            <EmptyState
              icon={TrendingUp}
              title={t(
                groupFilter.active
                  ? "activity.scaling.noMatch"
                  : "overview.scaling.empty",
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
