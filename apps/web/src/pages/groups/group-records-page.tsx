import {
  type Columns,
  DataTable,
  EmptyState,
  type MenuItem,
  PageHeader,
} from "@ogcloud/ui";
import { ArrowUpRight, type LucideIcon } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";
import { loadFailure } from "../../errors.ts";
import { useHeld } from "../../held.ts";
import { useListFilters } from "../../list-filters.ts";
import { ListCard, ListPage } from "../../list-page.tsx";
import { RecordDrawer } from "../../record-drawer.tsx";
import { ALL_GROUPS, GROUP_ONLY, GroupFilterBar } from "./group-filter.tsx";
import { useBackendGroupIds } from "./group-ids.ts";

/** The group a list of records is narrowed to, as its query takes it. */
export function useGroupRecords() {
  const list = useListFilters(GROUP_ONLY);
  const { group } = list.filters;
  return { list, query: group === ALL_GROUPS ? undefined : { groupId: group } };
}

interface GroupRecordsPageProps<T extends { id: string }> {
  /** What its texts go by. */
  area: "npcs" | "portals";
  icon: LucideIcon;
  /** The page's actions, for those who may change something. */
  actions?: ReactNode;
  list: ReturnType<typeof useGroupRecords>["list"];
  records: {
    data: { data: T[] } | undefined;
    error: unknown;
    refetch: () => unknown;
    isPending: boolean;
  };
  columns: Columns<T>;
  placeholder: T;
  onOpenPage: (record: T) => void;
  /** A record's delete, for those who may. */
  deleteItem: ((record: T) => MenuItem) | undefined;
  drawerTitle: (record: T) => ReactNode;
  picture?: (record: T) => ReactNode;
  /** The drawer's detail rows. */
  facts: (record: T) => ReactNode;
}

/** What stands in the worlds of groups, such as NPCs: a list to narrow by group, each record's facts beside it. */
export function GroupRecordsPage<T extends { id: string }>({
  area,
  icon,
  actions,
  list,
  records,
  columns,
  placeholder,
  onOpenPage,
  deleteItem,
  drawerTitle,
  picture,
  facts,
}: GroupRecordsPageProps<T>) {
  const { t } = useTranslation("web");
  const groupIds = useBackendGroupIds();
  const [opened, setOpened] = useState<T | null>(null);
  // The drawer follows the list's refreshes and slides out once its record is gone.
  const current =
    opened === null
      ? null
      : ((records.data?.data ?? []).find(({ id }) => id === opened.id) ?? null);
  const record = useHeld(current);
  const menuOf = (of: T): MenuItem[][] => [
    [
      {
        label: t(`${area}.open`),
        icon: ArrowUpRight,
        onSelect: () => onOpenPage(of),
      },
    ],
    ...(deleteItem === undefined ? [] : [[deleteItem(of)]]),
  ];
  return (
    <ListPage>
      <PageHeader title={t(`nav.${area}`)} actions={actions} />
      <GroupFilterBar groupIds={groupIds} list={list} />
      <ListCard>
        <DataTable
          label={t(`nav.${area}`)}
          data={records.data?.data ?? []}
          failure={loadFailure(records, t)}
          columns={columns}
          getRowId={({ id }) => id}
          placeholder={placeholder}
          actions={(of) => ({ menu: menuOf(of) })}
          onRowOpen={setOpened}
          loading={records.isPending}
          fills
          empty={
            <EmptyState
              icon={icon}
              title={t(list.active ? `${area}.noMatch` : `${area}.empty`)}
              description={t(`${area}.emptyDescription`)}
            />
          }
        />
      </ListCard>
      {record === null ? null : (
        <RecordDrawer
          open={current !== null}
          title={drawerTitle(record)}
          onClose={() => setOpened(null)}
          onOpenPage={() => onOpenPage(record)}
          picture={picture?.(record)}
        >
          {facts(record)}
        </RecordDrawer>
      )}
    </ListPage>
  );
}
