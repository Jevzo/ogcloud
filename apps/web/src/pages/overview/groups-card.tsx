import type { GroupOverview } from "@ogcloud/api-client";
import {
  Card,
  columnsFor,
  DataTable,
  EmptyState,
  type MenuGroup,
} from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { Layers } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { GroupLink } from "../../links.tsx";
import { Load, ServerCount } from "../../load.tsx";
import { useCanOpen } from "../../permissions.ts";
import { placeholderGroupOverview } from "../../placeholders.ts";
import { GroupStatusBadge } from "../groups/group-status.tsx";

const columns = columnsFor<GroupOverview>();

interface GroupsCardProps {
  groups: readonly GroupOverview[];
  /** Its whole menu, the way to its page first. */
  menuOf: (group: GroupOverview) => readonly MenuGroup[];
}

/** Every group with its servers, players against capacity, and state. */
export function GroupsCard({ groups, menuOf }: GroupsCardProps) {
  const { t } = useTranslation("web");
  const canOpen = useCanOpen("/groups");

  const groupColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor("id", {
          header: () => t("groups.columns.group"),
          meta: { text: "short" },
          cell: (cell) => <GroupLink own id={cell.getValue()} />,
        }),
        columns.display({
          id: "status",
          header: () => t("groups.columns.state"),
          cell: (cell) => <GroupStatusBadge group={cell.row.original} />,
        }),
        columns.accessor("type", {
          header: () => t("groups.columns.type"),
          cell: (cell) => t(`groups.type.${cell.getValue()}`),
        }),
        columns.accessor("running", {
          header: () => t("groups.columns.servers"),
          meta: { numeric: true },
          cell: (cell) => (
            <ServerCount
              running={cell.getValue()}
              pending={cell.row.original.pending}
            />
          ),
        }),
        columns.accessor("players", {
          header: () => t("groups.columns.players"),
          meta: { numeric: true },
          cell: (cell) => (
            <Load value={cell.getValue()} max={cell.row.original.capacity} />
          ),
        }),
      ]),
    [t],
  );

  return (
    <Card
      flush
      title={t("overview.groups.title")}
      actions={
        canOpen ? (
          <Link
            to="/groups"
            className="inline-flex min-h-6 items-center font-label text-accent text-small hover:underline"
          >
            {t("overview.groups.all")}
          </Link>
        ) : undefined
      }
    >
      <DataTable
        label={t("overview.groups.title")}
        data={groups}
        columns={groupColumns}
        getRowId={(group) => group.id}
        placeholder={placeholderGroupOverview}
        actions={menuOf}
        empty={
          <EmptyState
            icon={Layers}
            title={t("overview.groups.empty")}
            description={t("overview.groups.emptyDescription")}
          />
        }
      />
    </Card>
  );
}
