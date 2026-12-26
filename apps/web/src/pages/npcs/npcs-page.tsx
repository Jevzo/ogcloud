import type { NpcView } from "@ogcloud/api-client";
import { useNpcList } from "@ogcloud/api-client/react";
import {
  Button,
  columnsFor,
  DataTable,
  EmptyState,
  FilterBar,
  PageHeader,
} from "@ogcloud/ui";
import { Link, useNavigate } from "@tanstack/react-router";
import type { TFunction } from "i18next";
import { ArrowUpRight, Bot, Plus, Trash2 } from "lucide-react";
import { useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { DetailRow } from "../../details.tsx";
import { loadFailure } from "../../errors.ts";
import { useHeld } from "../../held.ts";
import { useListFilters } from "../../list-filters.ts";
import { ListCard, ListPage } from "../../list-page.tsx";
import { useCan } from "../../permissions.ts";
import { placeholderNpc } from "../../placeholders.ts";
import { RecordDrawer } from "../../record-drawer.tsx";
import { ALL_GROUPS, GroupFilter } from "../groups/group-filter.tsx";
import { useBackendGroupIds } from "../groups/group-ids.ts";
import { GroupLink } from "../groups/group-status.tsx";
import { useDeleteNpc } from "./npc-delete.tsx";
import { NpcTitleChip } from "./npc-look.tsx";

const COORDINATE_DIGITS = 1;

export const NPC_FILTERS = { rest: { group: ALL_GROUPS } };

const columns = columnsFor<NpcView>();

/** Every managed NPC, by group, with how its title looks and what its clicks do. */
export function NpcsPage() {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const canWrite = useCan("npcs:write");
  const groupIds = useBackendGroupIds();
  const { filters, set, active, clear } = useListFilters(NPC_FILTERS);
  const { group } = filters;
  const npcs = useNpcList(
    group === ALL_GROUPS ? undefined : { groupId: group },
  );
  const remove = useDeleteNpc();
  const [opened, setOpened] = useState<NpcView | null>(null);
  // The drawer follows the list's refreshes and slides out once its NPC is gone.
  const current =
    opened === null
      ? null
      : ((npcs.data?.data ?? []).find((npc) => npc.id === opened.id) ?? null);
  const npc = useHeld(current);
  const open = (id: string) =>
    navigate({ to: "/npcs/$npcId", params: { npcId: id } });

  const npcColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor("settings.title", {
          header: () => t("npcs.columns.title"),
          cell: (cell) => (
            <Link
              to="/npcs/$npcId"
              params={{ npcId: cell.row.original.id }}
              aria-label={cell.getValue() === "" ? t("npcs.open") : undefined}
            >
              <NpcTitleChip title={cell.getValue()} />
            </Link>
          ),
        }),
        columns.accessor("settings.groupId", {
          header: () => t("npcs.columns.group"),
          cell: (cell) => <GroupLink id={cell.getValue()} />,
        }),
        columns.accessor("settings.location", {
          header: () => t("npcs.columns.location"),
          enableSorting: false,
          cell: (cell) => (
            <span className="font-mono text-mono text-text-2">
              {placeOf(cell.getValue())}
            </span>
          ),
        }),
        columns.accessor((npc) => clicksOf(npc, t), {
          id: "click",
          header: () => t("npcs.columns.click"),
          cell: (cell) => (
            <span className="text-text-2">{cell.getValue()}</span>
          ),
        }),
      ]),
    [t],
  );

  return (
    <ListPage>
      <PageHeader
        title={t("nav.npcs")}
        actions={
          canWrite ? (
            <Button
              kind="primary"
              icon={Plus}
              onClick={() => navigate({ to: "/npcs/new" })}
            >
              {t("npcs.create.title")}
            </Button>
          ) : undefined
        }
      />
      <FilterBar onClear={active ? clear : undefined}>
        <GroupFilter
          groupIds={groupIds}
          value={group}
          onValueChange={(next) => set("group", next)}
        />
      </FilterBar>
      <ListCard>
        <DataTable
          label={t("nav.npcs")}
          data={npcs.data?.data ?? []}
          failure={loadFailure(npcs, t)}
          columns={npcColumns}
          getRowId={(npc) => npc.id}
          placeholder={placeholderNpc}
          actions={(npc) => ({
            menu: [
              [
                {
                  label: t("npcs.open"),
                  icon: ArrowUpRight,
                  onSelect: () => open(npc.id),
                },
              ],
              ...(canWrite
                ? [
                    [
                      {
                        label: t("npcs.delete.action"),
                        icon: Trash2,
                        danger: true,
                        onSelect: () => remove.ask(npc.id),
                      },
                    ],
                  ]
                : []),
            ],
          })}
          onRowOpen={setOpened}
          loading={npcs.isPending}
          fills
          empty={
            <EmptyState
              icon={Bot}
              title={t(active ? "npcs.noMatch" : "npcs.empty")}
              description={t("npcs.emptyDescription")}
            />
          }
        />
      </ListCard>
      {npc === null ? null : (
        <RecordDrawer
          open={current !== null}
          title={t("npcs.detail.title", { group: npc.settings.groupId })}
          onClose={() => setOpened(null)}
          onOpenPage={() => void open(npc.id)}
        >
          <DetailRow label={t("npcs.columns.title")}>
            <NpcTitleChip title={npc.settings.title} />
          </DetailRow>
          <DetailRow label={t("npcs.columns.group")}>
            <GroupLink id={npc.settings.groupId} />
          </DetailRow>
          <DetailRow label={t("npcs.columns.location")}>
            <span className="font-mono text-mono">
              {placeOf(npc.settings.location)}
            </span>
          </DetailRow>
          <DetailRow label={t("npcs.columns.click")}>
            {clicksOf(npc, t)}
          </DetailRow>
        </RecordDrawer>
      )}
      {remove.dialog}
    </ListPage>
  );
}

/** What clicking an NPC does; each click by its name when the two differ. */
function clicksOf({ settings }: NpcView, t: TFunction<"web">): string {
  const right = settings.rightClick?.groupId;
  const left = settings.leftClick?.groupId;
  if (right === left) {
    return right === undefined
      ? t("npcs.form.nothing")
      : t("npcs.form.moveTo", { group: right });
  }
  return [
    ...(right === undefined ? [] : [t("npcs.clicks.right", { group: right })]),
    ...(left === undefined ? [] : [t("npcs.clicks.left", { group: left })]),
  ].join(", ");
}

/** Where an NPC stands: its world, then x, y and z to a tenth of a block. */
function placeOf({ world, x, y, z }: NpcView["settings"]["location"]): string {
  return `${world} ${[x, y, z].map((n) => n.toFixed(COORDINATE_DIGITS)).join(" ")}`;
}
