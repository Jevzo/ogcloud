import type {
  NpcSettings,
  NpcView,
  TransferActionView,
} from "@ogcloud/api-client";
import { useNpcList } from "@ogcloud/api-client/react";
import { Button, columnsFor, PageHeader } from "@ogcloud/ui";
import { Link, useNavigate } from "@tanstack/react-router";
import { Bot, Plus } from "lucide-react";
import { useMemo } from "react";
import { Trans, useTranslation } from "react-i18next";
import { DetailRow, Mono } from "../../details.tsx";
import { GroupLink, RECORD_LINK } from "../../links.tsx";
import { ListPage } from "../../list-page.tsx";
import { inFull } from "../../paged.ts";
import { useCan } from "../../permissions.ts";
import { placeOf } from "../../place.ts";
import { placeholderNpc } from "../../placeholders.ts";
import { RecordList } from "../../record-list.tsx";
import { GroupFilterBar, useGroupRecords } from "../groups/group-filter.tsx";
import { useBackendGroupIds } from "../groups/group-ids.ts";
import { LeadsTo } from "../groups/leads-to.tsx";
import { useDeleteNpc } from "./npc-delete.tsx";
import { NpcTitleChip } from "./npc-look.tsx";
import { useNpcNames } from "./npc-name.ts";

const NONE: readonly NpcView[] = [];

const columns = columnsFor<NpcView>();

/** Every managed NPC, by group, with how its title looks and what its clicks do. */
export function NpcsPage() {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const canWrite = useCan("npcs:write");
  const { list, query } = useGroupRecords();
  const groupIds = useBackendGroupIds();
  const npcs = useNpcList(query);
  const { nameOf } = useNpcNames(npcs.data?.data ?? NONE);
  const remove = useDeleteNpc(nameOf);

  const npcColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor(nameOf, {
          id: "title",
          header: () => t("npcs.columns.title"),
          cell: (cell) => (
            <Link
              to="/npcs/$npcId"
              params={{ npcId: cell.row.original.id }}
              className={RECORD_LINK}
            >
              <NpcTitleChip
                title={cell.row.original.settings.title}
                name={cell.getValue()}
              />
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
            <Mono className="text-text-2">{placeOf(cell.getValue())}</Mono>
          ),
        }),
        columns.accessor(
          ({ settings }) =>
            settings.rightClick?.groupId ?? settings.leftClick?.groupId ?? "",
          {
            id: "click",
            header: () => t("npcs.columns.click"),
            cell: (cell) => (
              <span className="text-text-2">
                <Clicks settings={cell.row.original.settings} />
              </span>
            ),
          },
        ),
      ]),
    [t, nameOf],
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
          title: nameOf(npc),
          facts: (
            <>
              <DetailRow label={t("npcs.columns.title")}>
                <NpcTitleChip title={npc.settings.title} name={nameOf(npc)} />
              </DetailRow>
              <DetailRow label={t("npcs.columns.group")}>
                <GroupLink id={npc.settings.groupId} />
              </DetailRow>
              <DetailRow label={t("npcs.columns.location")}>
                <Mono>{placeOf(npc.settings.location)}</Mono>
              </DetailRow>
              <DetailRow label={t("npcs.columns.click")}>
                <Clicks settings={npc.settings} />
              </DetailRow>
            </>
          ),
        })}
      />
    </ListPage>
  );
}

/** What clicking an NPC does; each click by its name when the two differ. */
function Clicks({
  settings: { rightClick, leftClick },
}: {
  settings: NpcSettings;
}) {
  const { t } = useTranslation("web");
  if (rightClick == null && leftClick == null) return t("npcs.form.nothing");
  const leads = (key: "both" | "left" | "right", to: TransferActionView) => (
    <Trans
      t={t}
      i18nKey={`npcs.clicks.${key}`}
      components={{
        to: <LeadsTo groupId={to.groupId} strategy={to.routingStrategy} />,
      }}
    />
  );
  if (
    rightClick != null &&
    rightClick.groupId === leftClick?.groupId &&
    (rightClick.routingStrategy ?? null) === (leftClick.routingStrategy ?? null)
  )
    return leads("both", rightClick);
  return (
    <span className="inline-flex flex-wrap items-baseline gap-x-4">
      {rightClick == null ? null : <span>{leads("right", rightClick)}</span>}
      {leftClick == null ? null : <span>{leads("left", leftClick)}</span>}
    </span>
  );
}
