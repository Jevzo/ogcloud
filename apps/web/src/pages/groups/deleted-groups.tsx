import type { DeletedGroupView } from "@ogcloud/api-client";
import { useGroupDeleted } from "@ogcloud/api-client/react";
import { Card, columnsFor, DataTable, type Press } from "@ogcloud/ui";
import { Undo2 } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { agoColumn } from "../../columns.tsx";
import { loadFailure } from "../../errors.ts";
import { placeholderDeletedGroup } from "../../placeholders.ts";

const columns = columnsFor<DeletedGroupView>();

/** The groups that can still come back; nothing while there are none. */
export function DeletedGroups({
  restore,
}: {
  /** None for a role that may not bring one back. */
  restore: ((id: string) => ReturnType<Press>) | undefined;
}) {
  const { t } = useTranslation("web");
  const deleted = useGroupDeleted();
  const groups = deleted.data?.data ?? [];
  const deletedColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor((row) => row.group.id, {
          id: "id",
          header: () => t("fields.group"),
          meta: { text: "short" },
          cell: (cell) => <span className="font-label">{cell.getValue()}</span>,
        }),
        columns.accessor((row) => row.group.type, {
          id: "type",
          header: () => t("fields.type"),
          cell: (cell) => t(`groups.type.${cell.getValue()}`),
        }),
        columns.accessor((row) => row.group.runtime, {
          id: "runtime",
          header: () => t("fields.runtime"),
        }),
        agoColumn(
          columns,
          "deletedAt",
          t("fields.deleted"),
          (row) => row.deletedAt,
        ),
      ]),
    [t],
  );
  if (groups.length === 0) return null;
  return (
    <Card
      flush
      title={t("groups.deleted.title")}
      className="flex shrink-0 flex-col"
    >
      <p className="mb-2 px-4 text-small text-text-3">
        {t("groups.deleted.description")}
      </p>
      <div className="flex max-h-second-list flex-col">
        <DataTable
          label={t("groups.deleted.title")}
          data={groups}
          failure={loadFailure(deleted, t)}
          columns={deletedColumns}
          getRowId={({ group }) => group.id}
          placeholder={placeholderDeletedGroup}
          actions={
            restore === undefined
              ? undefined
              : ({ group }) => [
                  [
                    {
                      label: t("groups.actions.restore"),
                      icon: Undo2,
                      inline: true,
                      onSelect: () => restore(group.id),
                    },
                  ],
                ]
          }
          fills
          empty={null}
        />
      </div>
    </Card>
  );
}
