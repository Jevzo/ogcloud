import type { ServerView, ServerViewState } from "@ogcloud/api-client";
import { useServerList } from "@ogcloud/api-client/react";
import {
  Button,
  columnsFor,
  FilterBar,
  PageHeader,
  Segmented,
} from "@ogcloud/ui";
import { Plus, Server, SquareTerminal } from "lucide-react";
import { useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { Unknown } from "../../details.tsx";
import { GroupLink, ServerLink } from "../../links.tsx";
import { useListFilters } from "../../list-filters.ts";
import { ListPage, SearchFilter } from "../../list-page.tsx";
import { Load } from "../../load.tsx";
import { inFull } from "../../paged.ts";
import { placeholderServer } from "../../placeholders.ts";
import { RecordList } from "../../record-list.tsx";
import { LIVE_REFRESH_MS } from "../../timing.ts";
import { ALL_GROUPS, GroupFilter } from "../groups/group-filter.tsx";
import { useGroupIds } from "../groups/group-ids.ts";
import { CommandDialog } from "./command-dialog.tsx";
import { RequestServerDialog } from "./request-server-dialog.tsx";
import { useServerActions } from "./server-actions.tsx";
import { useServerContent } from "./server-content.tsx";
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
  const serverContent = useServerContent();
  const [requesting, setRequesting] = useState(false);
  const [commanding, setCommanding] = useState(false);

  const all = servers.data?.data ?? [];
  const query = filters.search.trim().toLowerCase();
  const states: readonly ServerViewState[] = PHASES[phase];
  const shown = all.filter(
    (server) =>
      (states.length === 0 || states.includes(server.state)) &&
      (group === ALL_GROUPS || server.groupId === group) &&
      // Logs name a server by its id.
      (query === "" ||
        server.displayName.includes(query) ||
        server.id.includes(query)),
  );

  const serverColumns = useMemo(() => {
    return columns.columns([
      columns.accessor("displayName", {
        header: () => t("servers.columns.server"),
        cell: (cell) => (
          <ServerLink own id={cell.row.original.id}>
            {cell.getValue()}
          </ServerLink>
        ),
      }),
      columns.accessor("state", {
        header: () => t("servers.columns.state"),
        cell: (cell) => <ServerStateBadge state={cell.getValue()} />,
      }),
      columns.accessor("groupId", {
        header: () => t("servers.columns.group"),
        meta: { text: "short" },
        cell: (cell) => <GroupLink id={cell.getValue()} />,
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
              {game == null ? <Unknown /> : t(`servers.game.${game}`)}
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

  const requestButton = actions.mayCommand ? (
    <Button kind="primary" icon={Plus} onClick={() => setRequesting(true)}>
      {t("servers.request.submit")}
    </Button>
  ) : undefined;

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
              {requestButton}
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
        <SearchFilter
          label={t("servers.filters.search")}
          value={filters.search}
          onChange={(next) => set("search", next)}
        />
      </FilterBar>
      <RecordList
        label={t("nav.servers")}
        list={inFull(servers, shown)}
        columns={serverColumns}
        getRowId={({ id }) => id}
        placeholder={placeholderServer}
        empty={{
          icon: Server,
          title: t("servers.empty.none"),
          description: t("servers.empty.noneDescription"),
          action: requestButton,
          narrowed:
            all.length > 0
              ? {
                  title: t("servers.empty.filtered"),
                  description: t("servers.empty.filteredDescription"),
                  clear,
                }
              : undefined,
        }}
        page={({ id }) => ({
          to: "/servers/$serverId",
          params: { serverId: id },
        })}
        actions={actions.actionsFor}
        drawer={serverContent}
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
