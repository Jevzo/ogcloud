import type { UpdateUserRequest, UserView } from "@ogcloud/api-client";
import {
  getMeGetQueryKey,
  getUserGetQueryKey,
  getUserListQueryKey,
  useUserGet,
  useUserUpdate,
} from "@ogcloud/api-client/react";
import { UserUpdateBody } from "@ogcloud/api-client/zod";
import { Card } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { useParams } from "@tanstack/react-router";
import { Users } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { z } from "zod";
import { Ago } from "../../ago.tsx";
import { ChangesCard } from "../../changes-card.tsx";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailPage } from "../../detail-page.tsx";
import { DetailRow } from "../../details.tsx";
import { RecordEditor, useDetailSave } from "../../editing.tsx";
import { contractSchema, useSettingsForm } from "../../form.tsx";
import { IdentityCard } from "../../identity-card.tsx";
import { isOwner, useIsOwner, useMe } from "../../permissions.ts";
import { placeholderUser } from "../../placeholders.ts";
import { emailAddress } from "./account-rules.ts";
import { useRoles } from "./roles.ts";
import { useUserActions } from "./user-actions.tsx";
import { LinkedPlayer, UserBadges } from "./user-look.tsx";

type UserSettings = Omit<UpdateUserRequest, "version">;

/** One dashboard user: name, email, role and access edited in place, with their account actions. */
export function UserPage() {
  const { userId } = useParams({ from: "/app/users/$userId" });
  const user = useUserGet(userId);

  return (
    <DetailPage
      area="users"
      icon={Users}
      query={user}
      subject={user.data?.data}
      placeholder={placeholderUser}
      idOf={({ id }) => id}
    >
      {(shown, loading) => <UserEditor user={shown} loading={loading} />}
    </DetailPage>
  );
}

function UserEditor({ user, loading }: { user: UserView; loading: boolean }) {
  const { t } = useTranslation("web");
  const { id: ownId } = useMe();
  const own = user.id === ownId;
  const queries = useQueryClient();
  const callerIsOwner = useIsOwner();
  const { options: roles } = useRoles();
  const actions = useUserActions(useLeaveDeleted("/users"));
  const update = useUserUpdate();
  const schema = useMemo(
    () =>
      contractSchema<{ settings: UserSettings }>(
        z.object({
          settings: UserUpdateBody.pick({
            username: true,
            roleId: true,
            enabled: true,
          }).extend({ email: emailAddress(t) }),
        }),
      ),
    [t],
  );
  const outcome = useDetailSave<UserView>(
    getUserGetQueryKey(user.id),
    getUserListQueryKey()[0],
  );

  const { form, changes, saving } = useSettingsForm({
    view: user,
    settingsOf: ({ username, email, roleId, enabled }) => ({
      username,
      email,
      roleId,
      enabled,
    }),
    schema,
    save: (settings, base) =>
      update.mutateAsync({
        id: base.id,
        data: { ...settings, version: base.version },
      }),
    ...outcome,
    onSaved: (answer) => {
      outcome.onSaved(answer);
      // The shell shows the caller's own name, and their role decides what it offers.
      if (own) {
        void queries.invalidateQueries({ queryKey: getMeGetQueryKey() });
      }
    },
  });

  return (
    <>
      <RecordEditor
        title={user.username}
        badges={<UserBadges user={user} />}
        record={user}
        actions={actions.actionsFor(user)}
        remove={actions.remove}
        form={form}
        canWrite={actions.canManage(user)}
        readOnlyNote={isOwner(user) ? t("users.detail.ownerOnly") : undefined}
        changes={changes}
        saving={saving}
        aside={
          <>
            <IdentityCard
              label={t("users.detail.id")}
              id={user.id}
              createdAt={user.createdAt}
            >
              <DetailRow label={t("users.columns.minecraft")}>
                <LinkedPlayer user={user} />
              </DetailRow>
              <DetailRow label={t("users.columns.lastLogin")}>
                <Ago at={user.lastLoginAt} className="" />
              </DetailRow>
            </IdentityCard>
            <ChangesCard
              about={{ actor: `user:${user.id}` }}
              enabled={!loading}
            />
          </>
        }
      >
        <Card title={t("users.detail.profile")}>
          <div className="flex flex-col gap-3">
            <form.AppField name="settings.username">
              {(field) => (
                <field.TextField
                  label={t("users.form.username")}
                  hint={t("users.form.usernameHint")}
                />
              )}
            </form.AppField>
            <form.AppField name="settings.email">
              {(field) => <field.TextField label={t("users.form.email")} />}
            </form.AppField>
          </div>
        </Card>
        <Card title={t("users.detail.access")}>
          <div className="flex flex-col gap-3">
            <form.AppField name="settings.roleId">
              {(field) => (
                <field.SelectField
                  label={t("users.form.role")}
                  hint={t(
                    !callerIsOwner
                      ? "users.form.roleOwnerOnly"
                      : own
                        ? "users.form.roleOwnHint"
                        : "users.form.roleHint",
                  )}
                  options={roles}
                  unlisted={user.roleName}
                  disabled={!callerIsOwner}
                />
              )}
            </form.AppField>
            <form.AppField name="settings.enabled">
              {(field) => (
                <field.SwitchField
                  label={t("users.form.enabled")}
                  description={t(
                    own
                      ? "users.form.enabledOwnHint"
                      : "users.form.enabledHint",
                  )}
                />
              )}
            </form.AppField>
          </div>
        </Card>
      </RecordEditor>
      {actions.dialogs}
    </>
  );
}
