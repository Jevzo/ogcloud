import type { PermissionGroupView } from "@ogcloud/api-client";
import {
  getPermissionGroupListQueryKey,
  usePermissionGroupCreate,
  usePermissionGroupList,
} from "@ogcloud/api-client/react";
import { PermissionGroupCreateBody } from "@ogcloud/api-client/zod";
import { Button, cn, columnsFor, PageHeader } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate } from "@tanstack/react-router";
import { Plus, Shield } from "lucide-react";
import { useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { monoColumn } from "../../columns.tsx";
import { DetailRow, Mono } from "../../details.tsx";
import { useFormat } from "../../format.ts";
import { RECORD_LINK } from "../../links.tsx";
import { ListPage } from "../../list-page.tsx";
import { NameIdDialog } from "../../name-id-dialog.tsx";
import { inFull } from "../../paged.ts";
import { useCan } from "../../permissions.ts";
import { placeholderPermissionGroup } from "../../placeholders.ts";
import { invalidatePaths } from "../../queries.ts";
import { RecordList } from "../../record-list.tsx";
import {
  DefaultBadge,
  RankChip,
  useDeletePermissionGroup,
} from "./rank-look.tsx";

const columns = columnsFor<PermissionGroupView>();

/** Every permission group, heaviest first, with how its players look in game. */
export function PermissionGroupsPage() {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const format = useFormat();
  const openGroup = (id: string) =>
    void navigate({
      to: "/permissions/$permissionGroupId",
      params: { permissionGroupId: id },
    });
  const canWrite = useCan("permissions:write");
  const groups = usePermissionGroupList();
  const remove = useDeletePermissionGroup();
  const queries = useQueryClient();
  const [creating, setCreating] = useState(false);
  const create = usePermissionGroupCreate({
    mutation: {
      onSettled: () =>
        invalidatePaths(queries, [getPermissionGroupListQueryKey()[0]]),
    },
  });
  const rows = [...(groups.data?.data ?? [])].sort(
    (a, b) => b.settings.weight - a.settings.weight,
  );

  const groupColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor("settings.name", {
          header: () => t("permissions.columns.name"),
          meta: { text: "short" },
          cell: (cell) => (
            <span className="flex items-center gap-2">
              <Link
                to="/permissions/$permissionGroupId"
                params={{ permissionGroupId: cell.row.original.id }}
                className={cn(RECORD_LINK, "min-w-0 truncate")}
              >
                {cell.getValue()}
              </Link>
              {cell.row.original.settings.defaultGroup ? (
                <DefaultBadge />
              ) : null}
            </span>
          ),
        }),
        monoColumn(
          columns,
          "id",
          t("permissions.columns.id"),
          (group) => group.id,
        ),
        columns.display({
          id: "look",
          header: () => t("permissions.columns.look"),
          cell: (cell) => (
            <RankChip display={cell.row.original.settings.display} />
          ),
        }),
        columns.accessor("settings.weight", {
          header: () => t("permissions.columns.weight"),
          meta: { numeric: true },
          cell: (cell) => format.number(cell.getValue()),
        }),
        columns.accessor(
          (group) => Object.keys(group.settings.permissions).length,
          {
            id: "nodes",
            header: () => t("permissions.columns.nodes"),
            meta: { numeric: true },
          },
        ),
      ]),
    [t, format],
  );

  const createButton = canWrite ? (
    <Button kind="primary" icon={Plus} onClick={() => setCreating(true)}>
      {t("permissions.create.title")}
    </Button>
  ) : undefined;

  return (
    <ListPage>
      <PageHeader title={t("nav.permissions")} actions={createButton} />
      <RecordList
        label={t("nav.permissions")}
        list={inFull(groups, rows)}
        columns={groupColumns}
        getRowId={({ id }) => id}
        placeholder={placeholderPermissionGroup}
        empty={{
          icon: Shield,
          title: t("permissions.empty"),
          description: t("permissions.emptyDescription"),
          action: createButton,
        }}
        page={({ id }) => ({
          to: "/permissions/$permissionGroupId",
          params: { permissionGroupId: id },
        })}
        remove={canWrite ? remove : undefined}
        mayRemove={({ settings }) => !settings.defaultGroup}
        drawer={({ id, settings }) => ({
          title: settings.name,
          badges: settings.defaultGroup ? <DefaultBadge /> : null,
          facts: (
            <>
              <DetailRow label={t("permissions.columns.id")}>
                <Mono>{id}</Mono>
              </DetailRow>
              <DetailRow label={t("permissions.columns.look")}>
                <RankChip display={settings.display} />
              </DetailRow>
              <DetailRow label={t("permissions.columns.weight")}>
                {format.number(settings.weight)}
              </DetailRow>
              <DetailRow label={t("permissions.columns.nodes")}>
                {Object.keys(settings.permissions).length}
              </DetailRow>
            </>
          ),
        })}
      />
      <NameIdDialog
        open={creating}
        onOpenChange={setCreating}
        title={t("permissions.create.title")}
        description={t("permissions.create.description")}
        submitLabel={t("permissions.create.submit")}
        name={{ label: t("permissions.form.name"), placeholder: "VIP" }}
        id={{
          label: t("permissions.form.id"),
          hint: t("permissions.form.idHint"),
          placeholder: "vip",
          schema: PermissionGroupCreateBody.shape.id,
          taken: (groups.data?.data ?? []).map(({ id }) => id),
        }}
        create={(id, name) =>
          create.mutateAsync({ data: { id, settings: blankGroup(name) } })
        }
        done={(name) => t("permissions.create.done", { name })}
        onCreated={openGroup}
      />
    </ListPage>
  );
}

/** A new permission group starts plain: no permissions, the player's name as it is. */
const blankGroup = (name: string) => ({
  name,
  weight: 0,
  defaultGroup: false,
  display: {
    chatPrefix: "",
    chatSuffix: "",
    nameFormat: "{name}",
    tabPrefix: "",
  },
  permissions: {},
});
