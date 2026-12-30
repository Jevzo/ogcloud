import { useOverviewGet, useOverviewHistory } from "@ogcloud/api-client/react";
import { Button, Loading, Note, PageHeader } from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { FileWarning, Plus } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { loadFailure } from "../../errors.ts";
import { LoadFailed } from "../../load-failed.tsx";
import { useCan, useCanOpen } from "../../permissions.ts";
import { placeholderOverview } from "../../placeholders.ts";
import { usePageItem } from "../../record-drawer.tsx";
import { HISTORY_REFRESH_MS } from "../../timing.ts";
import { useGroupActions } from "../groups/group-actions.tsx";
import { useGroupIds } from "../groups/group-ids.ts";
import { MaintenanceBadge } from "../network/maintenance-badge.tsx";
import { MaintenanceButton } from "../network/maintenance-button.tsx";
import { RequestServerDialog } from "../servers/request-server-dialog.tsx";
import { GroupsCard } from "./groups-card.tsx";
import { KpiRow } from "./kpi-row.tsx";
import { PausedCard } from "./paused-card.tsx";
import { PlayersCard } from "./players-card.tsx";
import { ScalingCard } from "./scaling-card.tsx";

// Thirds, like the KPI row above, so their edges line up. Each column stacks its own cards, so a card keeps its
// content's height instead of its neighbour's (D-0231).
const GRID = "grid grid-cols-3 items-start gap-6";
const COLUMN = "flex min-w-0 flex-col gap-6";

/** The network at a glance (D-0104): players, servers, groups and the autoscaler's latest decisions. */
export function OverviewPage() {
  const { t } = useTranslation("web");
  const overview = useOverviewGet();
  const history = useOverviewHistory(undefined, {
    query: { refetchInterval: HISTORY_REFRESH_MS },
  });
  const groupActions = useGroupActions();
  const pageItem = usePageItem();
  const groupIds = useGroupIds();
  const canOpenNetwork = useCanOpen("/network");

  const failure = loadFailure(overview, t);
  if (overview.data === undefined && failure !== undefined) {
    return (
      <div className="flex flex-col gap-6">
        <PageHeader
          title={t("nav.overview")}
          actions={
            <OverviewActions maintenance={undefined} groupIds={groupIds} />
          }
        />
        <LoadFailed failure={failure} />
      </div>
    );
  }
  const loading = overview.data === undefined;
  const data = overview.data?.data ?? placeholderOverview;

  return (
    <Loading when={loading}>
      <div className="flex flex-col gap-6">
        <PageHeader
          title={t("nav.overview")}
          badges={<MaintenanceBadge maintenance={data.maintenance} />}
          actions={
            <OverviewActions
              maintenance={data.maintenance}
              groupIds={groupIds}
            />
          }
        />
        {data.eulaAccepted ? null : (
          <Note
            tone="warning"
            icon={FileWarning}
            action={
              canOpenNetwork ? (
                <Link
                  to="/network"
                  className="font-label text-small underline-offset-2 hover:underline"
                >
                  {t("overview.eulaAction")}
                </Link>
              ) : undefined
            }
          >
            {t("overview.eula")}
          </Note>
        )}
        <KpiRow data={data} history={history.data?.data.points ?? []} />
        <div className={GRID}>
          <div className={`${COLUMN} col-span-2`}>
            <PlayersCard history={history} />
            <GroupsCard
              groups={data.groups}
              menuOf={(group) => {
                const page = groupActions.pageOf(group);
                return [
                  page === undefined ? [] : [pageItem(page)],
                  ...groupActions.actionsFor(group),
                ];
              }}
            />
          </div>
          <div className={COLUMN}>
            <PausedCard
              paused={data.groups.filter((group) => group.crashLoopPaused)}
              onResume={(group) => groupActions.request("resume", group)}
            />
            <ScalingCard entries={data.recentScaling} />
          </div>
        </div>
        {groupActions.dialogs}
      </div>
    </Loading>
  );
}

/**
 * Network maintenance and a new server, for those allowed to do either (D-0210: primary last). While nobody knows
 * whether [maintenance] is on, there is nothing to start or end.
 */
function OverviewActions({
  maintenance,
  groupIds,
}: {
  maintenance: boolean | undefined;
  groupIds: readonly string[];
}) {
  const { t } = useTranslation("web");
  const canMaintain = useCan("network:write");
  const canRequest = useCan("servers:command");
  const [requesting, setRequesting] = useState(false);

  return (
    <>
      {canMaintain && maintenance !== undefined ? (
        <MaintenanceButton maintenance={maintenance} />
      ) : null}
      {canRequest ? (
        <Button kind="primary" icon={Plus} onClick={() => setRequesting(true)}>
          {t("servers.request.submit")}
        </Button>
      ) : null}
      <RequestServerDialog
        open={requesting}
        onOpenChange={setRequesting}
        groupIds={groupIds}
      />
    </>
  );
}
