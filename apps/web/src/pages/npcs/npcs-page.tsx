import type { NpcView } from "@ogcloud/api-client";
import { useNpcList } from "@ogcloud/api-client/react";
import { Button, columnsFor, PageHeader } from "@ogcloud/ui";
import { Link, useNavigate } from "@tanstack/react-router";
import type { TFunction } from "i18next";
import { Bot, Plus } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { DetailRow, Mono } from "../../details.tsx";
import { GroupLink } from "../../links.tsx";
import { ListPage } from "../../list-page.tsx";
import { inFull } from "../../paged.ts";
import { useCan } from "../../permissions.ts";
import { placeholderNpc } from "../../placeholders.ts";
import { RecordList } from "../../record-list.tsx";
import { GroupFilterBar, useGroupRecords } from "../groups/group-filter.tsx";
import { useBackendGroupIds } from "../groups/group-ids.ts";
import { useDeleteNpc } from "./npc-delete.tsx";
import { NpcTitleChip } from "./npc-look.tsx";

const COORDINATE_DIGITS = 1;

const columns = columnsFor<NpcView>();

/** Every managed NPC, by group, with how its title looks and what its clicks do. */
export function NpcsPage() {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const canWrite = useCan("npcs:write");
  const { list, query } = useGroupRecords();
  const groupIds = useBackendGroupIds();
  const npcs = useNpcList(query);
  const remove = useDeleteNpc();

  const npcColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor("settings.title", {
          header: () => t("npcs.columns.title"),
          cell: (cell) => (
            <Link
              to="/npcs/$npcId"
              params={{ npcId: cell.row.original.id }}
              aria-label={
                cell.getValue() === "" ? t("actions.openPage") : undefined
              }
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

  const createButton = canWrite ? (
    <Button
      kind="primary"
      icon={Plus}
      onClick={() => void navigate({ to: "/npcs/new" })}
    >
      {t("npcs.create.title")}
    </Button>
  ) : undefined;

  return (
    <ListPage>
      <PageHeader title={t("nav.npcs")} actions={createButton} />
      <GroupFilterBar groupIds={groupIds} list={list} />
      <RecordList
        label={t("nav.npcs")}
        list={inFull(npcs)}
        columns={npcColumns}
        getRowId={({ id }) => id}
        placeholder={placeholderNpc}
        empty={{
          icon: Bot,
          title: t("npcs.empty"),
          description: t("npcs.emptyDescription"),
          action: createButton,
          narrowed: list.active
            ? { title: t("npcs.noMatch"), clear: list.clear }
            : undefined,
        }}
        page={({ id }) => ({ to: "/npcs/$npcId", params: { npcId: id } })}
        remove={canWrite ? remove : undefined}
        drawer={(npc) => ({
          title: t("npcs.detail.title", { group: npc.settings.groupId }),
          facts: (
            <>
              <DetailRow label={t("npcs.columns.title")}>
                <NpcTitleChip title={npc.settings.title} />
              </DetailRow>
              <DetailRow label={t("npcs.columns.group")}>
                <GroupLink id={npc.settings.groupId} />
              </DetailRow>
              <DetailRow label={t("npcs.columns.location")}>
                <Mono>{placeOf(npc.settings.location)}</Mono>
              </DetailRow>
              <DetailRow label={t("npcs.columns.click")}>
                {clicksOf(npc, t)}
              </DetailRow>
            </>
          ),
        })}
      />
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
