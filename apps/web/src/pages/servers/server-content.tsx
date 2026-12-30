import type { ServerView } from "@ogcloud/api-client";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { DetailRow, Mono } from "../../details.tsx";
import { GroupLink } from "../../links.tsx";
import { Load } from "../../load.tsx";
import type { DrawerContent } from "../../record-drawer.tsx";
import { ServerStateBadge, StateSince } from "./server-state.tsx";
import { VitalsRows } from "./server-vitals.tsx";

/** A server's key facts for the drawer beside the list (D-0231). */
export function useServerContent(): (server: ServerView) => DrawerContent {
  const { t } = useTranslation("web");
  return (server) => ({
    title: <Mono>{server.displayName}</Mono>,
    badges: <ServerStateBadge state={server.state} />,
    facts: (
      <>
        <DetailRow label={t("servers.columns.players")}>
          <Load value={server.players} max={server.maxPlayers} />
        </DetailRow>
        {server.vitals == null ? null : <VitalsRows vitals={server.vitals} />}
        <StateSince server={server} />
        {server.gameState == null ? null : (
          <DetailRow label={t("servers.columns.game")}>
            {t(`servers.game.${server.gameState}`)}
          </DetailRow>
        )}
        <DetailRow label={t("servers.columns.started")}>
          <Ago at={server.startedAt} className="" />
        </DetailRow>
        <DetailRow label={t("servers.columns.group")}>
          <GroupLink id={server.groupId} />
        </DetailRow>
        <DetailRow label={t("servers.detail.profile")}>
          {server.runtime}
        </DetailRow>
        <DetailRow label={t("servers.columns.heartbeat")}>
          <Ago at={server.lastHeartbeatAt} className="" />
        </DetailRow>
      </>
    ),
  });
}
