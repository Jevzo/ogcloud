import type { ServerView, ServerViewState } from "@ogcloud/api-client";
import { useServerList } from "@ogcloud/api-client/react";
import {
  Button,
  cn,
  columnsFor,
  DataTable,
  EmptyState,
  FilterBar,
  Input,
  PageHeader,
  Segmented,
} from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { Plus, Server, SquareTerminal } from "lucide-react";
import { useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { RECORD_LINK } from "../../columns.tsx";
import { loadFailure } from "../../errors.ts";
import { useListFilters } from "../../list-filters.ts";
import { ListCard, ListPage } from "../../list-page.tsx";
import { Load } from "../../load.tsx";
import { placeholderServer } from "../../placeholders.ts";
import { LIVE_REFRESH_MS } from "../../timing.ts";
import { ALL_GROUPS, GroupFilter } from "../groups/group-filter.tsx";
import { useGroupIds } from "../groups/group-ids.ts";
import { CommandDialog } from "./command-dialog.tsx";
import { RequestServerDialog } from "./request-server-dialog.tsx";
import { useServerActions } from "./server-actions.tsx";
import { ServerDrawer } from "./server-drawer.tsx";
import { ServerStateBadge } from "./server-state.tsx";
import { Tps } from "./server-vitals.tsx";

const PHASES = {
  all: [],
  running: ["RUNNING"],
  starting: ["REQUESTED", "PREPARING", "STARTING"],
  draining: ["DRAINING", "STOPPING"],
} as const satisfies Record<string, readonly ServerViewState[]>;
type Phase = keyof typeof PHASES;

export const SERVER_FILTERS = {
  rest: { phase: "all" as Phase, group: ALL_GROUPS, search: "" },
  takes: { phase: (value: string) => Object.hasOwn(PHASES, value) },
};

const columns = columnsFor<ServerView>();

/** Every live server, filtered by phase, group and name, with its actions in each row. */
export function ServersPage() {
  const { t } = useTranslation("web");
  const servers = useServerList(undefined, {
    query: { refetchInterval: LIVE_REFRESH_MS },
  });
  const groupIds = useGroupIds();
  const actions = useServerActions();
  const { filters, set, active, clear } = useListFilters(SERVER_FILTERS);
  const { phase, group } = filters;
  const [opened, setOpened] = useState<ServerView | null>(null);
  const [requesting, setRequesting] = useState(false);
  const [commanding, setCommanding] = useState(false);

  const all = servers.data?.data ?? [];
  const query = filters.search.trim().toLowerCase();
  const states: readonly ServerViewState[] = PHASES[phase];
  const shown = all.filter(
    (server) =>
      (states.length === 0 || states.includes(server.state)) &&
      (group === ALL_GROUPS || server.groupId === group) &&
      (query === "" || server.displayName.includes(query)),
  );

  const serverColumns = useMemo(() => {
    return columns.columns([
      columns.accessor("displayName", {
        header: () => t("servers.columns.server"),
        cell: (cell) => (
          <Link
            to="/servers/$serverId"
            params={{ serverId: cell.row.original.id }}
            className={cn(RECORD_LINK, "font-mono")}
          >
            {cell.getValue()}
          </Link>
        ),
      }),
      columns.accessor("state", {
        header: () => t("servers.columns.state"),
        cell: (cell) => <ServerStateBadge state={cell.getValue()} />,
      }),
      columns.accessor("groupId", {
        header: () => t("servers.columns.group"),
        meta: { text: "short" },
        cell: (cell) => <span className="text-text-2">{cell.getValue()}</span>,
      }),
      columns.accessor("players", {
        header: () => t("servers.columns.players"),
        meta: { numeric: true },
        cell: (cell) => (
          <Load value={cell.getValue()} max={cell.row.original.maxPlayers} />
        ),
      }),
      columns.accessor((server) => server.vitals?.tps ?? undefined, {
        id: "tps",
        header: () => t("servers.vitals.tps"),
        meta: { numeric: true },
        sortUndefined: "last",
        // The first click asks which one lags.
        sortDescFirst: false,
        cell: (cell) => <Tps tps={cell.getValue()} />,
      }),
      columns.accessor("gameState", {
        header: () => t("servers.columns.game"),
        cell: (cell) => {
          const game = cell.getValue();
          return (
            <span className="text-text-2">
              {game == null ? "—" : t(`servers.game.${game}`)}
            </span>
          );
        },
      }),
      columns.accessor("startedAt", {
        header: () => t("servers.columns.started"),
        cell: (cell) => <Ago at={cell.getValue()} />,
      }),
    ]);
  }, [t]);

  return (
    <ListPage>
      <PageHeader
        title={t("nav.servers")}
        actions={
          actions.mayCommand ? (
            <>
              <Button icon={SquareTerminal} onClick={() => setCommanding(true)}>
                {t("servers.actions.command")}
              </Button>
              <Button
                kind="primary"
                icon={Plus}
                onClick={() => setRequesting(true)}
              >
                {t("servers.request.submit")}
              </Button>
            </>
          ) : undefined
        }
      />
      <FilterBar onClear={active ? clear : undefined}>
        <Segmented
          label={t("servers.filters.phase")}
          options={(Object.keys(PHASES) as Phase[]).map((value) => ({
            value,
            label: t(`servers.filters.${value}`),
          }))}
          value={phase}
          onValueChange={(next) => set("phase", next)}
        />
        <GroupFilter
          groupIds={groupIds}
          value={group}
          onValueChange={(next) => set("group", next)}
        />
        <Input
          className="w-64"
          type="search"
          aria-label={t("servers.filters.search")}
          placeholder={t("servers.filters.search")}
          value={filters.search}
          onChange={(event) => set("search", event.target.value)}
        />
      </FilterBar>
      <ListCard>
        <DataTable
          label={t("nav.servers")}
          data={shown}
          failure={loadFailure(servers, t)}
          columns={serverColumns}
          getRowId={(server) => server.id}
          placeholder={placeholderServer}
          actions={actions.actionsFor}
          onRowOpen={setOpened}
          loading={servers.isPending}
          fills
          empty={
            <EmptyState
              icon={Server}
              title={
                all.length === 0
                  ? t("servers.empty.none")
                  : t("servers.empty.filtered")
              }
              description={
                all.length === 0
                  ? t("servers.empty.noneDescription")
                  : t("servers.empty.filteredDescription")
              }
            />
          }
        />
      </ListCard>
      <ServerDrawer
        server={
          // The drawer follows the live list, and closes when its server is gone.
          opened === null
            ? null
            : (all.find((server) => server.id === opened.id) ?? null)
        }
        onClose={() => setOpened(null)}
        actions={actions}
      />
      {actions.dialogs}
      <RequestServerDialog
        open={requesting}
        onOpenChange={setRequesting}
        groupIds={groupIds}
      />
      <CommandDialog
        open={commanding}
        onOpenChange={setCommanding}
        target={{ kind: "choose", groupIds }}
      />
    </ListPage>
  );
}
