import {
  Button,
  DataTable,
  EmptyState,
  type MenuGroup,
  type MenuItem,
} from "@ogcloud/ui";
import { FilterX, type LucideIcon } from "lucide-react";
import type { ComponentProps, ReactNode } from "react";
import { useTranslation } from "react-i18next";
import type { Deletion } from "./delete-action.tsx";
import { loadFailure } from "./errors.ts";
import { ListCard } from "./list-page.tsx";
import { LoadMore } from "./load-more.tsx";
import type { Loaded } from "./paged.ts";
import {
  type DrawerContent,
  RecordDrawer,
  type RecordPage,
  useOpened,
  usePageItem,
} from "./record-drawer.tsx";

interface EmptyListProps {
  icon: LucideIcon;
  /** What belongs here, for a list that holds nothing yet. */
  title: string;
  description: string;
  /** The first step: the page's own button that creates one. */
  action?: ReactNode;
  /** Set while filters narrow the list, which then only hides what is there. */
  narrowed?:
    | { title: string; description?: string; clear: () => void }
    | undefined;
}

/** What a list says without rows: its first step, or the way back when its filters leave nothing (D-0235). */
export function EmptyList({ icon, narrowed, ...nothing }: EmptyListProps) {
  const { t } = useTranslation("ui");
  if (narrowed === undefined) return <EmptyState icon={icon} {...nothing} />;
  const { title, description, clear } = narrowed;
  return (
    <EmptyState
      icon={icon}
      title={title}
      description={description}
      action={
        <Button icon={FilterX} onClick={clear}>
          {t("filters.clear")}
        </Button>
      }
    />
  );
}

interface RecordTableProps<T extends object>
  extends Pick<
    ComponentProps<typeof DataTable<T>>,
    "label" | "columns" | "placeholder" | "getRowId" | "fills"
  > {
  /** What was read: `inFull(query)`, or what `usePaged` answers. */
  list: Loaded<T>;
  empty: EmptyListProps;
  /** The record's own page; none where it has none, or for a role that may not open it. */
  page?: (record: T) => RecordPage | undefined;
  /** What leads there, unless it is the record's own page. */
  pageLabel?: string;
  /** What else can be done with a record; `inline` entries also stand in its row and its drawer (D-0210). */
  actions?: ((record: T) => readonly MenuGroup[]) | undefined;
  /** Its deletion, last in the menu, for those who may. */
  remove?: Deletion<T> | undefined;
  /** False for a record that has to stay, such as the default rank. */
  mayRemove?: (record: T) => boolean;
  /** What a click on a row shows beside the list. */
  drawer: (record: T) => DrawerContent;
}

/** The one list of a [ListPage], which scrolls inside its card while the page stands still. */
export function RecordList<T extends object>(
  props: Omit<RecordTableProps<T>, "fills">,
) {
  return (
    <ListCard>
      <RecordTable {...props} fills />
    </ListCard>
  );
}

/**
 * A table of records with a drawer for each, the same actions in both (D-0231), for a flush card that is one of
 * several on its page.
 */
export function RecordTable<T extends object>({
  list,
  empty,
  page,
  pageLabel,
  actions,
  remove,
  mayRemove = () => true,
  drawer,
  ...table
}: RecordTableProps<T>) {
  const { t } = useTranslation("web");
  const opened = useOpened(list.items, table.getRowId);
  const pageItem = usePageItem(pageLabel);
  const openPage = (record: T): MenuItem | undefined => {
    const target = page?.(record);
    return target === undefined ? undefined : pageItem(target);
  };
  const menuOf = (record: T): MenuGroup[] => {
    const open = openPage(record);
    return [
      ...(open === undefined ? [] : [[open]]),
      ...(actions?.(record) ?? []),
      ...(remove === undefined || !mayRemove(record)
        ? []
        : [[remove.itemFor(record)]]),
    ];
  };
  return (
    <>
      <DataTable
        {...table}
        data={list.items}
        failure={loadFailure(list, t)}
        actions={menuOf}
        onRowOpen={opened.show}
        loading={list.pending}
        partial={list.hasMore}
        empty={<EmptyList {...empty} />}
      />
      <LoadMore paged={list} />
      {opened.record === null ? null : (
        <RecordDrawer
          open={opened.open}
          onClose={opened.close}
          actions={actions?.(opened.record)}
          openPage={openPage(opened.record)}
          {...drawer(opened.record)}
        />
      )}
      {remove?.dialog}
    </>
  );
}
