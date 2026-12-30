import type { UpdateUserRequest, UserView } from "@ogcloud/api-client";
import {
  getMeGetQueryKey,
  getUserGetQueryKey,
  getUserListQueryKey,
  useUserGet,
  useUserUpdate,
} from "@ogcloud/api-client/react";
import { UserUpdateBody } from "@ogcloud/api-client/zod";
import { Badge, Button, Card, MoreMenu, PageHeader, Value } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { useParams } from "@tanstack/react-router";
import { KeyRound, LogOut, UserRound, Users } from "lucide-react";
import { useTranslation } from "react-i18next";
import { z } from "zod";
import { Ago } from "../../ago.tsx";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailPage } from "../../detail-page.tsx";
import { DetailRow } from "../../details.tsx";
import { EditorForm, EditorPage, useDetailSave } from "../../editing.tsx";
import { contractSchema, useSettingsForm } from "../../form.tsx";
import { IdentityCard } from "../../identity-card.tsx";
import { isOwner, useIsOwner, useMe } from "../../permissions.ts";
import { placeholderUser } from "../../placeholders.ts";
import { usePrivacyActions } from "../privacy/privacy-actions.tsx";
import { useRoleNames } from "./role-names.ts";
import { useUserActions } from "./user-actions.tsx";
import { UserStatusBadge } from "./user-status.tsx";

type UserSettings = Omit<UpdateUserRequest, "version">;

const SettingsForm = contractSchema<{ settings: UserSettings }>(
  z.object({
    settings: UserUpdateBody.pick({
      username: true,
      email: true,
      roleId: true,
      enabled: true,
    }),
  }),
);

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
      {(shown) => <UserEditor user={shown} />}
    </DetailPage>
  );
}

function UserEditor({ user }: { user: UserView }) {
  const { t } = useTranslation("web");
  const me = useMe();
  const queries = useQueryClient();
  const callerIsOwner = useIsOwner();
  const roles = useRoleNames();
  const leave = useLeaveDeleted("/users");
  const actions = useUserActions(leave);
  const privacy = usePrivacyActions(leave);
  const canWrite = actions.canManage(user);
  const update = useUserUpdate();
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
    schema: SettingsForm,
    save: (settings, base) =>
      update.mutateAsync({
        id: base.id,
        data: { ...settings, version: base.version },
      }),
    ...outcome,
    onSaved: (answer) => {
      outcome.onSaved(answer);
      // The shell shows the caller's own name, and their role decides what it offers.
      if (user.id === me.id) {
        void queries.invalidateQueries({ queryKey: getMeGetQueryKey() });
      }
    },
  });
  const items = actions.itemsFor(user);
  const subject = {
    kind: "user" as const,
    id: user.id,
    name: user.username,
    owner: isOwner(user),
  };

  return (
    <EditorPage>
      <PageHeader
        title={<Value>{user.username}</Value>}
        badges={
          <>
            <UserStatusBadge enabled={user.enabled} />
            {user.id === me.id ? (
              <Badge tone="highlight" icon={UserRound}>
                {t("users.you")}
              </Badge>
            ) : null}
          </>
        }
        actions={
          <>
            <MoreMenu
              groups={[
                items.unlink === undefined ? [] : [items.unlink],
                privacy.itemsFor(subject),
                canWrite ? [actions.remove.itemFor(user)] : [],
              ]}
            />
            {canWrite ? (
              <>
                <Button
                  icon={LogOut}
                  onClick={() => actions.open("signOut", user)}
                >
                  {t("users.actions.signOut")}
                </Button>
                {items.reset === undefined ? null : (
                  <Button
                    icon={KeyRound}
                    onClick={() => actions.open("reset", user)}
                  >
                    {t("users.actions.reset")}
                  </Button>
                )}
              </>
            ) : null}
          </>
        }
      />
      <EditorForm
        form={form}
        canWrite={canWrite}
        readOnlyNote={isOwner(user) ? t("users.detail.ownerOnly") : undefined}
        changes={changes}
        saving={saving}
        aside={
          <IdentityCard
            label={t("users.detail.id")}
            id={user.id}
            createdAt={user.createdAt}
          >
            <DetailRow label={t("users.columns.minecraft")}>
              {user.linkedPlayerName == null ? (
                <span className="text-text-3">{t("users.notLinked")}</span>
              ) : (
                <span className="font-mono text-mono">
                  {user.linkedPlayerName}
                </span>
              )}
            </DetailRow>
            <DetailRow label={t("users.columns.lastLogin")}>
              <Ago at={user.lastLoginAt} className="" />
            </DetailRow>
          </IdentityCard>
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
                  hint={
                    callerIsOwner
                      ? t("users.form.roleHint")
                      : t("users.form.roleOwnerOnly")
                  }
                  options={roles.options}
                  disabled={!callerIsOwner}
                />
              )}
            </form.AppField>
            <form.AppField name="settings.enabled">
              {(field) => (
                <field.SwitchField
                  label={t("users.form.enabled")}
                  description={t("users.form.enabledHint")}
                />
              )}
            </form.AppField>
          </div>
        </Card>
      </EditorForm>
      {actions.dialogs}
      {actions.remove.dialog}
      {privacy.dialogs}
    </EditorPage>
  );
}
