import { useServerGet } from "@ogcloud/api-client/react";
import {
  Button,
  Card,
  isNearlyFull,
  KpiTile,
  Loading,
  PageHeader,
  Value,
} from "@ogcloud/ui";
import { useParams } from "@tanstack/react-router";
import { ServerOff } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { DetailFallback, isUnavailable } from "../../detail-page.tsx";
import { DetailRow, Details } from "../../details.tsx";
import { useFormat } from "../../format.ts";
import { IdentityCard } from "../../identity-card.tsx";
import { MoreMenu } from "../../more-menu.tsx";
import { useCan } from "../../permissions.ts";
import { placeholderServer } from "../../placeholders.ts";
import { LIVE_REFRESH_MS } from "../../timing.ts";
import { GroupLink } from "../groups/group-status.tsx";
import { usePlayerActions } from "../players/player-actions.tsx";
import { OnlineTable } from "../players/players-page.tsx";
import { SERVER_ACTION_ICONS, useServerActions } from "./server-actions.tsx";
import { ServerStateBadge } from "./server-state.tsx";
import { VitalsTiles } from "./server-vitals.tsx";

// Its everyday actions are buttons; the others stand in the menu before them.
const SHOWN_ACTIONS = ["command", "move", "stop"] as const;

/** One server: its players, where it is in its life, and what can be done to it. */
export function ServerPage() {
  const { t } = useTranslation("web");
  const { serverId } = useParams({ from: "/app/servers/$serverId" });
  const server = useServerGet(serverId, {
    query: { refetchInterval: LIVE_REFRESH_MS },
  });
  const actions = useServerActions();
  const playerActions = usePlayerActions();
  const format = useFormat();
  const proxy = server.data?.data.groupType === "PROXY";
  const canSeePlayers = useCan("players:read");
  const here = useMemo(() => ({ id: serverId, proxy }), [serverId, proxy]);

  if (isUnavailable(server)) {
    return <DetailFallback area="servers" icon={ServerOff} query={server} />;
  }
  const loading = server.data === undefined;
  const view = server.data?.data ?? placeholderServer;

  return (
    <Loading when={loading}>
      <div className="flex flex-col gap-6">
        <PageHeader
          title={<Value className="font-mono">{view.displayName}</Value>}
          badges={<ServerStateBadge state={view.state} />}
          actions={
            <>
              <MoreMenu
                groups={[
                  actions.itemsFor(view, ["push"]),
                  actions.itemsFor(view, ["kick", "kill"]),
                ].filter((group) => group.length > 0)}
              />
              {SHOWN_ACTIONS.map((action) =>
                actions.can(action, view) ? (
                  <Button
                    key={action}
                    icon={SERVER_ACTION_ICONS[action]}
                    onClick={() => actions.open(action, view)}
                  >
                    {t(`servers.actions.${action}`)}
                  </Button>
                ) : null,
              )}
            </>
          }
        />
        <div className="grid grid-cols-[minmax(0,1fr)_minmax(var(--container-side-min),0.6fr)] items-start gap-6">
          <div className="flex min-w-0 flex-col gap-6">
            {/* As many columns as the server has tiles. */}
            <div className="grid auto-cols-fr grid-flow-col gap-6">
              <KpiTile
                label={t("servers.columns.players")}
                value={view.players}
                format={format.number}
                caption={t("groups.limit", {
                  max: format.number(view.maxPlayers),
                })}
                warn={isNearlyFull(view.players, view.maxPlayers)}
              />
              {view.vitals == null ? null : (
                <VitalsTiles vitals={view.vitals} />
              )}
            </div>
            {canSeePlayers ? (
              <Card
                flush
                title={t(
                  proxy ? "servers.detail.throughHere" : "servers.detail.here",
                )}
              >
                <OnlineTable
                  actions={playerActions}
                  server={here}
                  enabled={!loading}
                />
              </Card>
            ) : null}
          </div>
          <div className="flex min-w-0 flex-col gap-6">
            {/* The title's badge names the state; this card says since when and the rest. */}
            <Card title={t("servers.detail.status")}>
              <Details>
                <DetailRow label={t("servers.detail.since")}>
                  <Ago at={view.stateSince} className="" />
                </DetailRow>
                {view.gameState == null ? null : (
                  <DetailRow label={t("servers.columns.game")}>
                    {t(`servers.game.${view.gameState}`)}
                  </DetailRow>
                )}
                <DetailRow label={t("servers.columns.started")}>
                  <Ago at={view.startedAt} className="" />
                </DetailRow>
                <DetailRow label={t("servers.columns.heartbeat")}>
                  <Ago at={view.lastHeartbeatAt} className="" />
                </DetailRow>
                <DetailRow label={t("servers.columns.group")}>
                  <GroupLink id={view.groupId} />
                </DetailRow>
                <DetailRow label={t("servers.detail.profile")}>
                  {view.runtime}
                </DetailRow>
              </Details>
            </Card>
            <IdentityCard
              label={t("servers.detail.id")}
              id={view.id}
              hint={t("servers.detail.idHint")}
            />
          </div>
        </div>
        {actions.dialogs}
        {playerActions.dialogs}
      </div>
    </Loading>
  );
}
