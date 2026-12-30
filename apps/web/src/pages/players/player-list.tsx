import type { SessionView } from "@ogcloud/api-client";
import type { columnsFor } from "@ogcloud/ui";
import { Users } from "lucide-react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { DetailRow, Unknown } from "../../details.tsx";
import { PlayerLink } from "../../links.tsx";
import { useCan } from "../../permissions.ts";
import type { RecordPage } from "../../record-drawer.tsx";
import { StandingBadges, useStanding } from "../moderation/player-standing.tsx";
import { ServerMention } from "../servers/server-mention.tsx";
import { OnlineBadge } from "./online-badge.tsx";
import type { PlayerRef, usePlayerActions } from "./player-actions.tsx";

interface Named {
  uuid: string;
  name: string;
}

/** The player's name, linking to their page; sortable by name. */
export function nameColumn<T extends Named>(
  columns: ReturnType<typeof columnsFor<T>>,
  header: string,
) {
  return columns.accessor((player) => player.name, {
    id: "name",
    header: () => header,
    cell: (cell) => (
      <PlayerLink own uuid={cell.row.original.uuid}>
        {cell.getValue()}
      </PlayerLink>
    ),
  });
}

export interface PlayerListProps {
  /** Whose names start with it. */
  search?: string | undefined;
  /** Takes the filters off again. */
  clear?: (() => void) | undefined;
  actions: ReturnType<typeof usePlayerActions>;
}

/** What the lists of players have in common: where each leads, what can be done, and what they say without rows. */
export function usePlayerList<T extends Named>({
  empty,
  search,
  rank,
  clear,
  actions,
  refOf,
}: PlayerListProps & {
  empty: "online" | "here" | "known";
  /** Who holds it, for a list that a rank narrows too. */
  rank?: string | undefined;
  refOf: (player: T) => PlayerRef;
}) {
  const { t } = useTranslation("web");
  const byRank = rank !== undefined && search === undefined;
  return {
    actions: (player: T) => actions.actionsFor(refOf(player)),
    getRowId: ({ uuid }: Named) => uuid,
    page: ({ uuid }: Named): RecordPage => ({
      to: "/players/$playerId",
      params: { playerId: uuid },
    }),
    empty: {
      icon: Users,
      title: t(`players.empty.${empty}`),
      description: t(`players.empty.${empty}Description`),
      narrowed:
        clear === undefined
          ? undefined
          : byRank
            ? { title: t("players.empty.noRank"), clear }
            : {
                title: t("players.empty.noMatch"),
                description: t("players.empty.noMatchDescription"),
                clear,
              },
    },
  };
}

/** What a player's page has beside the name: whether they are on, and what holds them back. */
export function PlayerBadges({
  uuid,
  online,
}: {
  uuid: string;
  online: boolean;
}) {
  const standing = useStanding(uuid);
  return (
    <>
      <OnlineBadge online={online} />
      <StandingBadges standing={standing} />
    </>
  );
}

/** Where somebody is who is online, and since when. */
export function SessionRows({ session }: { session: SessionView }) {
  const { t } = useTranslation("web");
  const canSeeServers = useCan("servers:read");
  return (
    <>
      {canSeeServers ? (
        <>
          <DetailRow label={t("players.columns.server")}>
            {session.serverId == null ? (
              <Unknown />
            ) : (
              <ServerMention id={session.serverId} />
            )}
          </DetailRow>
          <DetailRow label={t("players.columns.proxy")}>
            <ServerMention id={session.proxyId} />
          </DetailRow>
        </>
      ) : null}
      <DetailRow label={t("players.columns.connected")}>
        <Ago at={session.connectedAt} className="" />
      </DetailRow>
    </>
  );
}
