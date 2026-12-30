import type { PlayerView } from "@ogcloud/api-client";
import {
  getPlayerKnownQueryKey,
  usePlayerKnownHook,
} from "@ogcloud/api-client/react";
import { columnsFor } from "@ogcloud/ui";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { agoColumn } from "../../columns.tsx";
import { DetailRow } from "../../details.tsx";
import { usePaged } from "../../paged.ts";
import { placeholderPlayer } from "../../placeholders.ts";
import { RecordTable } from "../../record-list.tsx";
import { LIVE_REFRESH_MS } from "../../timing.ts";
import { OnlineBadge } from "./online-badge.tsx";
import { refOf } from "./player-actions.tsx";
import {
  nameColumn,
  PlayerBadges,
  type PlayerListProps,
  SessionRows,
  usePlayerList,
} from "./player-list.tsx";
import { RankCell } from "./rank-cell.tsx";

const columns = columnsFor<PlayerView>();

// What the API stores as last seen is the login while somebody is on, so they sort before everybody who left.
const seenAt = ({ session, lastSeenAt }: PlayerView): number =>
  session == null ? Date.parse(lastSeenAt) : Number.POSITIVE_INFINITY;

/** Everyone the network has seen, found by name and by the rank they hold. */
export function KnownTable({
  search,
  rank,
  clear,
  actions,
}: PlayerListProps & { rank: string | undefined }) {
  const { t } = useTranslation("web");
  const fetchKnown = usePlayerKnownHook();
  const params = {
    ...(search === undefined ? {} : { name: search }),
    ...(rank === undefined ? {} : { permissionGroupId: rank }),
  };
  const known = usePaged(
    getPlayerKnownQueryKey(params),
    (page) => fetchKnown({ ...params, ...page }),
    { refetchInterval: LIVE_REFRESH_MS },
  );

  const knownColumns = useMemo(
    () =>
      columns.columns([
        nameColumn(columns, t("players.columns.player")),
        columns.accessor("permissionGroupId", {
          header: () => t("players.columns.rank"),
          cell: (cell) => (
            <RankCell
              groupId={cell.getValue()}
              expiresAt={cell.row.original.rankExpiresAt}
            />
          ),
        }),
        columns.accessor(seenAt, {
          id: "lastSeen",
          header: () => t("players.columns.lastSeen"),
          cell: ({ row: { original } }) =>
            original.session == null ? (
              <Ago at={original.lastSeenAt} />
            ) : (
              <OnlineBadge online />
            ),
        }),
        agoColumn(
          columns,
          "firstSeen",
          t("players.columns.firstSeen"),
          (player) => player.firstSeenAt,
        ),
      ]),
    [t],
  );

  const table = usePlayerList({
    empty: "known",
    search,
    rank,
    clear,
    actions,
    refOf,
  });

  return (
    <RecordTable
      {...table}
      label={t("players.everyone")}
      list={known}
      columns={knownColumns}
      placeholder={placeholderPlayer}
      fills
      drawer={({ session, ...player }) => ({
        title: player.name,
        badges: <PlayerBadges uuid={player.uuid} online={session != null} />,
        facts: (
          <>
            <DetailRow label={t("players.columns.rank")}>
              <RankCell
                groupId={player.permissionGroupId}
                expiresAt={player.rankExpiresAt}
              />
            </DetailRow>
            {session == null ? (
              <DetailRow label={t("players.columns.lastSeen")}>
                <Ago at={player.lastSeenAt} className="" />
              </DetailRow>
            ) : (
              <SessionRows session={session} />
            )}
            <DetailRow label={t("players.columns.firstSeen")}>
              <Ago at={player.firstSeenAt} className="" />
            </DetailRow>
          </>
        ),
      })}
    />
  );
}
