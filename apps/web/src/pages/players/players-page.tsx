import type { OnlinePlayerView, PlayerView } from "@ogcloud/api-client";
import {
  getPlayerKnownQueryKey,
  getPlayerOnlineQueryKey,
  usePlayerKnownHook,
  usePlayerOnlineHook,
} from "@ogcloud/api-client/react";
import { columnsFor, PageHeader, Segmented } from "@ogcloud/ui";
import { Users } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { DetailRow, Mono } from "../../details.tsx";
import { PlayerLink } from "../../links.tsx";
import { useListFilters } from "../../list-filters.ts";
import { ListCard, ListPage } from "../../list-page.tsx";
import { usePaged } from "../../paged.ts";
import {
  placeholderOnlinePlayer,
  placeholderPlayer,
} from "../../placeholders.ts";
import type { RecordPage } from "../../record-drawer.tsx";
import { RecordTable } from "../../record-list.tsx";
import { LIVE_REFRESH_MS } from "../../timing.ts";
import { useServerName } from "../servers/server-names.ts";
import { type PlayerRef, usePlayerActions } from "./player-actions.tsx";
import { PlayerSearch } from "./player-search.tsx";
import { RankCell } from "./rank-cell.tsx";

type View = "online" | "everyone";

export const PLAYER_FILTERS = {
  rest: { view: "online" as View, search: "" },
  takes: { view: (value: string) => value === "everyone" },
};

interface Named {
  uuid: string;
  name: string;
}

/** The player's name, linking to their page; sortable by name. */
function nameColumn<T extends Named>(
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

/** What the lists of players have in common: where each leads, what can be done, and what they say without rows. */
function usePlayerList<T extends Named>({
  empty,
  search,
  clear,
  actions,
  refOf,
}: PlayerListProps & {
  empty: "online" | "here" | "known";
  refOf: (player: T) => PlayerRef;
}) {
  const { t } = useTranslation("web");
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
        search === "" || clear === undefined
          ? undefined
          : {
              title: t("players.empty.noMatch"),
              description: t("players.empty.noMatchDescription"),
              clear,
            },
    },
  };
}

interface PlayerListProps {
  search?: string | undefined;
  /** Takes the search off again. */
  clear?: (() => void) | undefined;
  actions: ReturnType<typeof usePlayerActions>;
}

/** Who is online now, and everyone the network has seen, searchable by name. */
export function PlayersPage() {
  const { t } = useTranslation("web");
  const { filters, settled, set } = useListFilters(PLAYER_FILTERS);
  const actions = usePlayerActions();
  const filtered = {
    search: settled.search,
    clear: () => set("search", ""),
  };

  return (
    <ListPage>
      <PageHeader title={t("nav.players")} />
      <div className="flex flex-wrap items-center gap-2">
        <Segmented
          label={t("players.view")}
          options={[
            { value: "online", label: t("players.online") },
            { value: "everyone", label: t("players.everyone") },
          ]}
          value={filters.view}
          onValueChange={(view) => set("view", view)}
        />
        <PlayerSearch
          value={filters.search}
          onChange={(next) => set("search", next)}
        />
      </div>
      <ListCard>
        {filters.view === "online" ? (
          <OnlineTable {...filtered} actions={actions} />
        ) : (
          <KnownTable {...filtered} actions={actions} />
        )}
      </ListCard>
      {actions.dialogs}
    </ListPage>
  );
}

const onlineColumns = columnsFor<OnlinePlayerView>();

/** Online players, found by name (D-0223); on a server's page, only that server's or proxy's (D-0232). */
export function OnlineTable({
  search = "",
  clear,
  actions,
  server,
  enabled = true,
}: PlayerListProps & {
  /** A server whose players to list; its own column goes, since every row would repeat it. */
  server?: { id: string; proxy: boolean };
  /** Off until the page around it knows what to ask for; it shows itself loading meanwhile. */
  enabled?: boolean;
}) {
  const { t } = useTranslation("web");
  const serverName = useServerName();
  const fetchOnline = usePlayerOnlineHook();
  const params = {
    ...(search === "" ? {} : { name: search }),
    ...(server === undefined ? {} : { serverId: server.id }),
  };
  const online = usePaged(
    getPlayerOnlineQueryKey(params),
    (page) => fetchOnline({ ...params, ...page }),
    { refetchInterval: LIVE_REFRESH_MS, enabled },
  );

  const columns = useMemo(
    () =>
      onlineColumns.columns([
        nameColumn(onlineColumns, t("players.columns.player")),
        onlineColumns.accessor("session.permissionGroupId", {
          header: () => t("players.columns.rank"),
          cell: (cell) => <RankCell groupId={cell.getValue()} />,
        }),
        ...(server !== undefined && !server.proxy
          ? []
          : [
              onlineColumns.accessor("session.serverId", {
                header: () => t("players.columns.server"),
                cell: (cell) => (
                  <span className="font-mono text-mono text-text-2">
                    {serverName(cell.getValue())}
                  </span>
                ),
              }),
            ]),
        ...(server?.proxy
          ? []
          : [
              onlineColumns.accessor("session.proxyId", {
                header: () => t("players.columns.proxy"),
                cell: (cell) => (
                  <span className="font-mono text-mono text-text-2">
                    {serverName(cell.getValue())}
                  </span>
                ),
              }),
            ]),
        onlineColumns.accessor("session.connectedAt", {
          header: () => t("players.columns.connected"),
          cell: (cell) => <Ago at={cell.getValue()} />,
        }),
      ]),
    [t, serverName, server],
  );

  const refOf = (player: OnlinePlayerView): PlayerRef => ({
    uuid: player.uuid,
    name: player.name,
    permissionGroupId: player.session.permissionGroupId,
    online: true,
    serverId: player.session.serverId ?? undefined,
  });
  const table = usePlayerList({
    empty: server === undefined ? "online" : "here",
    search,
    clear,
    actions,
    refOf,
  });

  return (
    <RecordTable
      {...table}
      label={t("players.online")}
      list={online}
      columns={columns}
      placeholder={placeholderOnlinePlayer}
      fills={server === undefined}
      drawer={(player) => ({
        title: player.name,
        facts: (
          <>
            <DetailRow label={t("players.columns.rank")}>
              <RankCell groupId={player.session.permissionGroupId} />
            </DetailRow>
            <DetailRow label={t("players.columns.server")}>
              <Mono>{serverName(player.session.serverId)}</Mono>
            </DetailRow>
            <DetailRow label={t("players.columns.proxy")}>
              <Mono>{serverName(player.session.proxyId)}</Mono>
            </DetailRow>
            <DetailRow label={t("players.columns.connected")}>
              <Ago at={player.session.connectedAt} className="" />
            </DetailRow>
          </>
        ),
      })}
    />
  );
}

const knownColumns = columnsFor<PlayerView>();

function KnownTable({ search = "", clear, actions }: PlayerListProps) {
  const { t } = useTranslation("web");
  const fetchKnown = usePlayerKnownHook();
  const params = search === "" ? {} : { name: search };
  const known = usePaged(
    getPlayerKnownQueryKey(params),
    (page) => fetchKnown({ ...params, ...page }),
    { refetchInterval: LIVE_REFRESH_MS },
  );

  const columns = useMemo(
    () =>
      knownColumns.columns([
        nameColumn(knownColumns, t("players.columns.player")),
        knownColumns.accessor("permissionGroupId", {
          header: () => t("players.columns.rank"),
          cell: (cell) => (
            <RankCell
              groupId={cell.getValue()}
              expiresAt={cell.row.original.rankExpiresAt}
            />
          ),
        }),
        knownColumns.accessor("lastSeenAt", {
          header: () => t("players.columns.lastSeen"),
          cell: (cell) => <Ago at={cell.getValue()} />,
        }),
        knownColumns.accessor("firstSeenAt", {
          header: () => t("players.columns.firstSeen"),
          cell: (cell) => <Ago at={cell.getValue()} />,
        }),
      ]),
    [t],
  );

  const refOf = (player: PlayerView): PlayerRef => ({
    uuid: player.uuid,
    name: player.name,
    permissionGroupId: player.permissionGroupId,
    online: player.session != null,
    serverId: player.session?.serverId ?? undefined,
  });
  const table = usePlayerList({
    empty: "known",
    search,
    clear,
    actions,
    refOf,
  });

  return (
    <RecordTable
      {...table}
      label={t("players.everyone")}
      list={known}
      columns={columns}
      placeholder={placeholderPlayer}
      fills
      drawer={(player) => ({
        title: player.name,
        facts: (
          <>
            <DetailRow label={t("players.columns.rank")}>
              <RankCell
                groupId={player.permissionGroupId}
                expiresAt={player.rankExpiresAt}
              />
            </DetailRow>
            <DetailRow label={t("players.columns.lastSeen")}>
              <Ago at={player.lastSeenAt} className="" />
            </DetailRow>
            <DetailRow label={t("players.columns.firstSeen")}>
              <Ago at={player.firstSeenAt} className="" />
            </DetailRow>
          </>
        ),
      })}
    />
  );
}
