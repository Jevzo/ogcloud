import type { OnlinePlayerView } from "@ogcloud/api-client";
import {
  getPlayerOnlineQueryKey,
  usePlayerOnlineHook,
} from "@ogcloud/api-client/react";
import { columnsFor, FilterBar, PageHeader, Segmented } from "@ogcloud/ui";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { agoColumn } from "../../columns.tsx";
import { DetailRow, Unknown } from "../../details.tsx";
import { useListFilters } from "../../list-filters.ts";
import { ListCard, ListPage } from "../../list-page.tsx";
import { usePaged } from "../../paged.ts";
import { useCan } from "../../permissions.ts";
import { placeholderOnlinePlayer } from "../../placeholders.ts";
import { RecordTable } from "../../record-list.tsx";
import { LIVE_REFRESH_MS } from "../../timing.ts";
import { ALL_RANKS, RankFilter } from "../permissions/rank-filter.tsx";
import { ServerMention } from "../servers/server-mention.tsx";
import { useServerName } from "../servers/server-names.ts";
import { KnownTable } from "./known-table.tsx";
import { usePlayerActions } from "./player-actions.tsx";
import {
  nameColumn,
  PlayerBadges,
  type PlayerListProps,
  SessionRows,
  usePlayerList,
} from "./player-list.tsx";
import { PlayerSearch } from "./player-search.tsx";
import { RankCell } from "./rank-cell.tsx";

type View = "online" | "everyone";

export const PLAYER_FILTERS = {
  rest: { view: "online" as View, search: "", rank: ALL_RANKS },
  takes: { view: (value: string) => value === "everyone" },
};

/** Who is online now, and everyone the network has seen, found by name and by rank. */
export function PlayersPage() {
  const { t } = useTranslation("web");
  const { filters, settled, set } = useListFilters(PLAYER_FILTERS);
  const actions = usePlayerActions();
  const everyone = filters.view === "everyone";
  // Which of the two lists is shown narrows neither, so clearing leaves it.
  const clear = () => {
    set("search", "");
    set("rank", ALL_RANKS);
  };
  const narrowed =
    filters.search !== "" || (everyone && filters.rank !== ALL_RANKS);
  const list = {
    search: settled.search,
    clear: narrowed ? clear : undefined,
    actions,
  };

  return (
    <ListPage>
      <PageHeader title={t("nav.players")} />
      <FilterBar onClear={list.clear}>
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
        {/* The API finds the players it knows by rank, not the sessions. */}
        {everyone ? (
          <RankFilter
            value={filters.rank}
            onValueChange={(rank) => set("rank", rank)}
          />
        ) : null}
      </FilterBar>
      <ListCard>
        {everyone ? (
          <KnownTable {...list} rank={settled.rank} />
        ) : (
          <OnlineTable {...list} />
        )}
      </ListCard>
      {actions.dialogs}
    </ListPage>
  );
}

const columns = columnsFor<OnlinePlayerView>();

/** Online players, found by name (D-0223); on a server's page, only that server's or proxy's (D-0232). */
export function OnlineTable({
  search,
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
  const canSeeServers = useCan("servers:read");
  const serverName = useServerName();
  const fetchOnline = usePlayerOnlineHook();
  const params = {
    ...(search === undefined ? {} : { name: search }),
    ...(server === undefined ? {} : { serverId: server.id }),
  };
  const online = usePaged(
    getPlayerOnlineQueryKey(params),
    (page) => fetchOnline({ ...params, ...page }),
    { refetchInterval: LIVE_REFRESH_MS, enabled },
  );

  const onlineColumns = useMemo(() => {
    const serverColumn = (key: "server" | "proxy") => {
      const idOf = ({ session }: OnlinePlayerView) => session[`${key}Id`];
      return columns.accessor((player) => serverName(idOf(player)), {
        id: key,
        header: () => t(`players.columns.${key}`),
        cell: ({ row }) => {
          const id = idOf(row.original);
          return id == null ? <Unknown /> : <ServerMention id={id} />;
        },
      });
    };
    return columns.columns([
      nameColumn(columns, t("players.columns.player")),
      columns.accessor("session.permissionGroupId", {
        header: () => t("players.columns.rank"),
        cell: (cell) => <RankCell groupId={cell.getValue()} />,
      }),
      ...(canSeeServers && (server === undefined || server.proxy)
        ? [serverColumn("server")]
        : []),
      ...(canSeeServers && !server?.proxy ? [serverColumn("proxy")] : []),
      agoColumn(
        columns,
        "connected",
        t("players.columns.connected"),
        ({ session }) => session.connectedAt,
      ),
    ]);
  }, [t, serverName, server, canSeeServers]);

  const table = usePlayerList({
    empty: server === undefined ? "online" : "here",
    search,
    clear,
    actions,
    refOf: ({ uuid, name, session }: OnlinePlayerView) => ({
      uuid,
      name,
      permissionGroupId: session.permissionGroupId,
      online: true,
      serverId: session.serverId ?? undefined,
    }),
  });

  return (
    <RecordTable
      {...table}
      label={t("players.online")}
      list={online}
      columns={onlineColumns}
      placeholder={placeholderOnlinePlayer}
      fills={server === undefined}
      drawer={({ uuid, name, session }) => ({
        title: name,
        badges: <PlayerBadges uuid={uuid} online />,
        facts: (
          <>
            <DetailRow label={t("players.columns.rank")}>
              <RankCell groupId={session.permissionGroupId} />
            </DetailRow>
            <SessionRows session={session} />
          </>
        ),
      })}
    />
  );
}
