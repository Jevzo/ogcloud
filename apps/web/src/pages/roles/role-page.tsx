import type { RoleView, UpdateRoleRequest } from "@ogcloud/api-client";
import {
  getRoleListQueryKey,
  useRoleList,
  useRoleUpdate,
} from "@ogcloud/api-client/react";
import { RoleUpdateBody } from "@ogcloud/api-client/zod";
import { Card, Loading, useLoading, Value } from "@ogcloud/ui";
import { Link, useParams } from "@tanstack/react-router";
import { KeyRound } from "lucide-react";
import { useTranslation } from "react-i18next";
import { z } from "zod";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailPage } from "../../detail-page.tsx";
import { RecordEditor, useListSave } from "../../editing.tsx";
import { loadFailure } from "../../errors.ts";
import { contractSchema, useSettingsForm } from "../../form.tsx";
import { IdentityCard } from "../../identity-card.tsx";
import { RECORD_LINK } from "../../links.tsx";
import { LoadFailed } from "../../load-failed.tsx";
import { useCan, useIsOwner } from "../../permissions.ts";
import { placeholderRole } from "../../placeholders.ts";
import { useEveryUser } from "../users/every-user.ts";
import { PermissionsCard } from "./permission-picker.tsx";
import { RoleBadge, useDeleteRole } from "./role-look.tsx";

type RoleSettings = Pick<UpdateRoleRequest, "name" | "permissions">;

const SettingsForm = contractSchema<{ settings: RoleSettings }>(
  z.object({
    settings: RoleUpdateBody.pick({ name: true, permissions: true }),
  }),
);

/** One role: its name and permissions, edited in place by owners (D-0094); built-in roles are fixed (D-0089). */
export function RolePage() {
  const { roleId } = useParams({ from: "/app/roles/$roleId" });
  const roles = useRoleList();
  const role = roles.data?.data.find((candidate) => candidate.id === roleId);

  return (
    <DetailPage
      area="roles"
      icon={KeyRound}
      query={roles}
      subject={role}
      placeholder={placeholderRole}
      idOf={({ id }) => id}
    >
      {(shown) => <RoleEditor role={shown} />}
    </DetailPage>
  );
}

function RoleEditor({ role }: { role: RoleView }) {
  const { t } = useTranslation("web");
  const loading = useLoading();
  const isOwner = useIsOwner();
  // Until the role is there, nothing says that it is fixed.
  const canWrite = isOwner && (loading || !role.builtIn);
  const update = useRoleUpdate();
  const remove = useDeleteRole(useLeaveDeleted("/roles"));
  const outcome = useListSave<RoleView>(
    getRoleListQueryKey(),
    ({ id }) => id === role.id,
  );

  const { form, changes, saving } = useSettingsForm({
    view: role,
    settingsOf: ({ name, permissions }) => ({ name, permissions }),
    schema: SettingsForm,
    save: (settings, base) =>
      update.mutateAsync({
        id: base.id,
        data: { ...settings, version: base.version },
      }),
    ...outcome,
  });

  return (
    <RecordEditor
      title={role.name}
      badges={<RoleBadge role={role} />}
      record={role}
      remove={remove}
      form={form}
      canWrite={canWrite}
      readOnlyNote={
        role.builtIn && !loading
          ? t("roles.detail.builtInNote")
          : t("roles.detail.ownerOnly")
      }
      changes={changes}
      saving={saving}
      aside={
        <>
          <MembersCard roleId={role.id} />
          <IdentityCard label={t("roles.columns.id")} id={role.id} />
        </>
      }
    >
      <Card title={t("roles.form.basics")}>
        <form.AppField name="settings.name">
          {(field) => <field.TextField label={t("roles.form.name")} />}
        </form.AppField>
      </Card>
      <form.Field name="settings.permissions">
        {(field) => (
          <PermissionsCard
            value={field.state.value}
            onChange={field.handleChange}
            disabled={!canWrite}
          />
        )}
      </form.Field>
    </RecordEditor>
  );
}

/** Who holds the role, for readers of users; the users page has everyone. */
function MembersCard({ roleId }: { roleId: string }) {
  const { t } = useTranslation("web");
  const canRead = useCan("users:read");
  const users = useEveryUser(canRead);
  if (!canRead) return null;
  const failure = loadFailure(users, t);
  if (users.data === undefined) {
    return failure !== undefined ? (
      <LoadFailed failure={failure} />
    ) : (
      <Card title={t("roles.detail.membersTitle")}>
        <Loading when>
          <Value>{t("roles.detail.noMembers")}</Value>
        </Loading>
      </Card>
    );
  }
  const members = users.data.filter((user) => user.roleId === roleId);
  return (
    <Card title={t("roles.detail.members", { count: members.length })}>
      {members.length === 0 ? (
        <p className="text-text-3">{t("roles.detail.noMembers")}</p>
      ) : (
        <ul className="flex flex-col gap-1.5">
          {members.map((user) => (
            <li
              key={user.id}
              className="flex items-center justify-between gap-3"
            >
              <Link
                to="/users/$userId"
                params={{ userId: user.id }}
                className={RECORD_LINK}
              >
                {user.username}
              </Link>
              <span className="truncate text-meta text-text-3">
                {user.email}
              </span>
            </li>
          ))}
        </ul>
      )}
    </Card>
  );
}
