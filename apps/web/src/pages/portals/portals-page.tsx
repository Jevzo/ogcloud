import type { PortalSettings, PortalView } from "@ogcloud/api-client";
import { usePortalList } from "@ogcloud/api-client/react";
import { columnsFor } from "@ogcloud/ui";
import { Link, useNavigate } from "@tanstack/react-router";
import { DoorOpen } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { RECORD_LINK } from "../../columns.tsx";
import { DetailRow } from "../../details.tsx";
import { useCan } from "../../permissions.ts";
import { placeholderPortal } from "../../placeholders.ts";
import {
  GroupRecordsPage,
  useGroupRecords,
} from "../groups/group-records-page.tsx";
import { GroupLink } from "../groups/group-status.tsx";
import { useDeletePortal } from "./portal-delete.tsx";
import {
  blocksOf,
  PortalPreview,
  PortalThumb,
  placeOf,
} from "./portal-look.tsx";

const columns = columnsFor<PortalView>();

/** Every portal that moves players, by group, with its shape and where it leads (D-0361). */
export function PortalsPage() {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const canWrite = useCan("portals:write");
  const { list, query } = useGroupRecords();
  const portals = usePortalList(query);
  const remove = useDeletePortal();

  const portalColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor("settings.name", {
          header: () => t("portals.columns.name"),
          cell: (cell) => (
            <span className="inline-flex items-center gap-2">
              <PortalThumb place={cell.row.original.place} />
              <Link
                to="/portals/$portalId"
                params={{ portalId: cell.row.original.id }}
                className={RECORD_LINK}
              >
                {cell.getValue()}
              </Link>
            </span>
          ),
        }),
        columns.accessor("groupId", {
          header: () => t("portals.columns.group"),
          cell: (cell) => <GroupLink id={cell.getValue()} />,
        }),
        columns.accessor("settings.targetGroupId", {
          header: () => t("portals.columns.target"),
          cell: (cell) => <Target settings={cell.row.original.settings} />,
        }),
        columns.accessor("place", {
          header: () => t("portals.columns.location"),
          enableSorting: false,
          cell: (cell) => (
            <span className="font-mono text-mono text-text-2">
              {placeOf(cell.getValue())}
            </span>
          ),
        }),
        columns.accessor((portal) => blocksOf(portal.place), {
          id: "blocks",
          header: () => t("portals.columns.blocks"),
          meta: { numeric: true },
          cell: (cell) => cell.getValue().toLocaleString("en"),
        }),
      ]),
    [t],
  );

  return (
    <>
      <GroupRecordsPage
        area="portals"
        icon={DoorOpen}
        list={list}
        records={portals}
        columns={portalColumns}
        placeholder={placeholderPortal}
        onOpenPage={({ id }) =>
          void navigate({ to: "/portals/$portalId", params: { portalId: id } })
        }
        deleteItem={canWrite ? remove.itemFor : undefined}
        drawerTitle={({ settings }) => settings.name}
        picture={({ place }) => <PortalPreview place={place} />}
        facts={(portal) => (
          <>
            <DetailRow label={t("portals.columns.group")}>
              <GroupLink id={portal.groupId} />
            </DetailRow>
            <DetailRow label={t("portals.columns.target")}>
              <Target settings={portal.settings} />
            </DetailRow>
            <DetailRow label={t("portals.columns.location")}>
              <span className="font-mono text-mono">
                {placeOf(portal.place)}
              </span>
            </DetailRow>
          </>
        )}
      />
      {remove.dialog}
    </>
  );
}

/** The group a portal leads to, and how its server is picked when not as in the rest of the network. */
function Target({
  settings: { targetGroupId, routingStrategy },
}: {
  settings: PortalSettings;
}) {
  const { t } = useTranslation("web");
  return (
    <span className="inline-flex items-baseline gap-2">
      <GroupLink id={targetGroupId} />
      {routingStrategy == null ? null : (
        <span className="text-meta text-text-3">
          {t(`network.routing.names.${routingStrategy}`)}
        </span>
      )}
    </span>
  );
}
