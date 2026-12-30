import type { RoleView } from "@ogcloud/api-client";
import {
  getRoleListQueryKey,
  useRoleCreate,
  useRoleList,
} from "@ogcloud/api-client/react";
import { RoleCreateBody } from "@ogcloud/api-client/zod";
import { Button, columnsFor, PageHeader } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate } from "@tanstack/react-router";
import { KeyRound, Plus } from "lucide-react";
import { useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { monoColumn } from "../../columns.tsx";
import { DetailRow, Mono } from "../../details.tsx";
import { RECORD_LINK } from "../../links.tsx";
import { ListPage } from "../../list-page.tsx";
import { NameIdDialog } from "../../name-id-dialog.tsx";
import { inFull } from "../../paged.ts";
import { useIsOwner } from "../../permissions.ts";
import { placeholderRole } from "../../placeholders.ts";
import { invalidatePaths } from "../../queries.ts";
import { RecordList } from "../../record-list.tsx";
import { HeldRights } from "./held-rights.tsx";
import { RoleBadge, useDeleteRole } from "./role-look.tsx";

const columns = columnsFor<RoleView>();

/** Every role: the four built in (D-0089) and the network's own, with what each may do. */
export function RolesPage() {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const isOwner = useIsOwner();
  const roles = useRoleList();
  const remove = useDeleteRole();
  const queries = useQueryClient();
  const [creating, setCreating] = useState(false);
  const openRole = (roleId: string) =>
    void navigate({ to: "/roles/$roleId", params: { roleId } });
  const create = useRoleCreate({
    mutation: {
      onSettled: () => invalidatePaths(queries, [getRoleListQueryKey()[0]]),
    },
  });

  const roleColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor("name", {
          header: () => t("roles.columns.name"),
          meta: { text: "short" },
          cell: (cell) => (
            <Link
              to="/roles/$roleId"
              params={{ roleId: cell.row.original.id }}
              className={RECORD_LINK}
            >
              {cell.getValue()}
            </Link>
          ),
        }),
        monoColumn(columns, "id", t("roles.columns.id"), (role) => role.id),
        columns.accessor("builtIn", {
          header: () => t("roles.columns.type"),
          cell: ({ row }) => <RoleBadge role={row.original} />,
        }),
        columns.accessor((role) => role.permissions.length, {
          id: "permissions",
          header: () => t("roles.columns.permissions"),
          meta: { numeric: true },
        }),
      ]),
    [t],
  );

  const createButton = isOwner ? (
    <Button kind="primary" icon={Plus} onClick={() => setCreating(true)}>
      {t("roles.create.title")}
    </Button>
  ) : undefined;

  return (
    <ListPage>
      <PageHeader title={t("nav.roles")} actions={createButton} />
      <RecordList
        label={t("nav.roles")}
        list={inFull(roles)}
        columns={roleColumns}
        getRowId={({ id }) => id}
        placeholder={placeholderRole}
        empty={{
          icon: KeyRound,
          title: t("roles.empty"),
          description: t("roles.emptyDescription"),
          action: createButton,
        }}
        page={({ id }) => ({ to: "/roles/$roleId", params: { roleId: id } })}
        remove={isOwner ? remove : undefined}
        mayRemove={({ builtIn }) => !builtIn}
        drawer={(role) => ({
          title: role.name,
          badges: <RoleBadge role={role} />,
          facts: (
            <>
              <DetailRow label={t("roles.columns.id")}>
                <Mono>{role.id}</Mono>
              </DetailRow>
              <DetailRow label={t("roles.columns.permissions")}>
                <HeldRights permissions={role.permissions} />
              </DetailRow>
            </>
          ),
        })}
      />
      <NameIdDialog
        open={creating}
        onOpenChange={setCreating}
        title={t("roles.create.title")}
        description={t("roles.create.description")}
        submitLabel={t("roles.create.title")}
        name={{
          label: t("roles.form.name"),
          placeholder: t("roles.form.namePlaceholder"),
        }}
        id={{
          label: t("roles.form.id"),
          hint: t("roles.form.idHint"),
          placeholder: "support",
          schema: RoleCreateBody.shape.id,
          taken: (roles.data?.data ?? []).map(({ id }) => id),
        }}
        create={(id, name) =>
          create.mutateAsync({ data: { id, name, permissions: [] } })
        }
        done={(name) => t("roles.create.done", { name })}
        onCreated={(id) => openRole(id)}
      />
    </ListPage>
  );
}
