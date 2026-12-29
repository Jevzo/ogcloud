import { Card, DataTable, EmptyState } from "@ogcloud/ui";
import type { UseQueryResult } from "@tanstack/react-query";
import { ArrowUpRight, type LucideIcon } from "lucide-react";
import { type ComponentProps, type ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";
import type { useDeleteRecord } from "../../delete-action.tsx";
import { loadFailure } from "../../errors.ts";
import { useHeld } from "../../held.ts";
import { useCan } from "../../permissions.ts";
import { RecordDrawer } from "../../record-drawer.tsx";

interface Named {
  id: string;
  settings: { name: string };
}

interface RecordsTabProps<T extends Named>
  extends Pick<
    ComponentProps<typeof DataTable<T>>,
    "label" | "columns" | "placeholder"
  > {
  icon: LucideIcon;
  records: UseQueryResult<{ data: T[] }, unknown>;
  empty: string;
  emptyDescription: string;
  remove: ReturnType<typeof useDeleteRecord<T>>;
  onOpenPage: (id: string) => void;
  badges: (record: T) => ReactNode;
  picture?: (record: T) => ReactNode;
  /** The record's facts in its drawer. */
  children: (record: T) => ReactNode;
}

/** What the team sets up for moderation, a table of it with a drawer for each. */
export function RecordsTab<T extends Named>({
  icon,
  records,
  empty,
  emptyDescription,
  remove,
  onOpenPage,
  badges,
  picture,
  children,
  ...table
}: RecordsTabProps<T>) {
  const { t } = useTranslation("web");
  const canConfigure = useCan("moderation:configure");
  const [opened, setOpened] = useState<string | null>(null);
  const rows = records.data?.data ?? [];
  const current = rows.find(({ id }) => id === opened) ?? null;
  // The drawer slides out still showing what it showed.
  const shown = useHeld(current);
  return (
    <>
      <Card flush>
        <DataTable
          {...table}
          data={rows}
          failure={loadFailure(records, t)}
          getRowId={({ id }) => id}
          actions={(row) => ({
            menu: [
              [
                {
                  label: t("actions.openPage"),
                  icon: ArrowUpRight,
                  onSelect: () => onOpenPage(row.id),
                },
              ],
              ...(canConfigure ? [[remove.itemFor(row)]] : []),
            ],
          })}
          onRowOpen={({ id }) => setOpened(id)}
          loading={records.isPending}
          empty={
            <EmptyState
              icon={icon}
              title={empty}
              description={emptyDescription}
            />
          }
        />
      </Card>
      {shown === null ? null : (
        <RecordDrawer
          open={current !== null}
          title={shown.settings.name}
          badges={badges(shown)}
          onClose={() => setOpened(null)}
          onOpenPage={() => onOpenPage(shown.id)}
          picture={picture?.(shown)}
        >
          {children(shown)}
        </RecordDrawer>
      )}
      {remove.dialog}
    </>
  );
}
