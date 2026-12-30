import type { ScalingLogView } from "@ogcloud/api-client";
import {
  getLogScalingQueryKey,
  useLogScalingHook,
} from "@ogcloud/api-client/react";
import { columnsFor, DataTable, EmptyState } from "@ogcloud/ui";
import { TrendingUp } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { agoColumn } from "../../columns.tsx";
import { Unknown } from "../../details.tsx";
import { loadFailure } from "../../errors.ts";
import { GroupLink } from "../../links.tsx";
import { useListFilters } from "../../list-filters.ts";
import { ListCard } from "../../list-page.tsx";
import { usePaged } from "../../paged.ts";
import { useCan } from "../../permissions.ts";
import { placeholderScaling } from "../../placeholders.ts";
import {
  ALL_GROUPS,
  GROUP_ONLY,
  GroupFilterBar,
} from "../groups/group-filter.tsx";
import { useGroupIds } from "../groups/group-ids.ts";
import { ServerMention } from "../servers/server-mention.tsx";

const columns = columnsFor<ScalingLogView>();

/** The autoscaler's decisions, newest first, for every group or one. */
export function ScalingTab() {
  const { t } = useTranslation("web");
  const fetchScaling = useLogScalingHook();
  const groupIds = useGroupIds();
  const canReadServers = useCan("servers:read");
  const list = useListFilters(GROUP_ONLY);
  const { active } = list;
  const { group } = list.filters;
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
        columns.accessor("action", {
          header: () => t("activity.scaling.decision"),
          cell: (cell) => t(`activity.scaling.actions.${cell.getValue()}`),
        }),
        ...(canReadServers
          ? [
              columns.accessor("serverId", {
                header: () => t("servers.columns.server"),
                cell: (cell) => {
                  const id = cell.getValue();
                  return id == null ? <Unknown /> : <ServerMention id={id} />;
                },
              }),
            ]
          : []),
        columns.accessor("groupId", {
          header: () => t("groups.columns.group"),
          meta: { text: "short" },
          cell: (cell) => <GroupLink id={cell.getValue()} />,
        }),
        columns.accessor("reason", {
          header: () => t("activity.scaling.reason"),
          cell: (cell) => (
            <span className="text-text-2">
              {t(`overview.scaling.reasons.${cell.getValue()}`)}
            </span>
          ),
        }),
      ]),
    [t, canReadServers],
  );

  return (
    <div className="flex min-h-0 flex-col gap-6">
      <GroupFilterBar groupIds={groupIds} list={list} />
      <ListCard paged={scaling}>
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
      </ListCard>
    </div>
  );
}
