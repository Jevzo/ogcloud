import type { GroupOverview } from "@ogcloud/api-client";
import {
  Card,
  columnsFor,
  DataTable,
  EmptyState,
  type MenuGroup,
} from "@ogcloud/ui";
import { Link, useNavigate } from "@tanstack/react-router";
import { Layers } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { playersColumn } from "../../columns.tsx";
import { ALL_LINK } from "../../event-item.tsx";
import { GroupLink } from "../../links.tsx";
import { ServerCount } from "../../load.tsx";
import { useCanOpen } from "../../permissions.ts";
import { placeholderGroupOverview } from "../../placeholders.ts";
import { GroupStatusBadges } from "../groups/group-status.tsx";

const columns = columnsFor<GroupOverview>();

interface GroupsCardProps {
  groups: readonly GroupOverview[];
  /** Its whole menu, the way to its page first. */
  menuOf: (group: GroupOverview) => readonly MenuGroup[];
}

/** Every group with its state, servers, and players against capacity; the Groups page has the rest. */
export function GroupsCard({ groups, menuOf }: GroupsCardProps) {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const canOpen = useCanOpen("/groups");

  const groupColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor("id", {
          header: () => t("fields.group"),
          meta: { text: "short" },
          cell: (cell) => <GroupLink own id={cell.getValue()} />,
        }),
        columns.display({
          id: "status",
          header: () => t("fields.state"),
          cell: (cell) => <GroupStatusBadges group={cell.row.original} />,
        }),
        columns.accessor("running", {
          header: () => t("fields.servers"),
          meta: { numeric: true },
          cell: (cell) => (
            <ServerCount
              running={cell.getValue()}
              pending={cell.row.original.pending}
            />
          ),
        }),
        playersColumn(columns, t("fields.players"), (group) => group.capacity),
      ]),
    [t],
  );

  return (
    <Card
      flush
      title={t("overview.groups.title")}
      actions={
        canOpen ? (
          <Link to="/groups" className={ALL_LINK}>
            {t("fields.allGroups")}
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
        onRowOpen={
          canOpen
            ? ({ id }) =>
                void navigate({
                  to: "/groups/$groupId",
                  params: { groupId: id },
                })
            : undefined
        }
        empty={
          <EmptyState
            icon={Layers}
            title={t("groups.empty")}
            description={t("groups.emptyDescription")}
          />
        }
      />
    </Card>
  );
}
