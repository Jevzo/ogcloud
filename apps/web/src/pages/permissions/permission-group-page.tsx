import type {
  PermissionGroupSettings,
  PermissionGroupView,
} from "@ogcloud/api-client";
import {
  getPermissionGroupGetQueryKey,
  getPermissionGroupListQueryKey,
  usePermissionGroupGet,
  usePermissionGroupUpdate,
} from "@ogcloud/api-client/react";
import { PermissionGroupUpdateBody } from "@ogcloud/api-client/zod";
import { Card } from "@ogcloud/ui";
import { useStore } from "@tanstack/react-form";
import { useParams } from "@tanstack/react-router";
import { Shield } from "lucide-react";
import { useTranslation } from "react-i18next";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailPage } from "../../detail-page.tsx";
import { RecordEditor, useRecordForm } from "../../editing.tsx";
import { settingsSchema } from "../../form.tsx";
import { IdentityCard } from "../../identity-card.tsx";
import { LookCard } from "../../look-card.tsx";
import { useCan } from "../../permissions.ts";
import { placeholderPermissionGroup } from "../../placeholders.ts";
import { useTextValidator } from "../../texts.ts";
import { HoldersCard } from "./holders.tsx";
import { invalidNode, PermissionsEditor } from "./permissions-editor.tsx";
import {
  DefaultBadge,
  RankLook,
  useDeletePermissionGroup,
} from "./rank-look.tsx";

const SettingsForm = settingsSchema<PermissionGroupSettings>(
  PermissionGroupUpdateBody,
);

/** A rank's page: its look and permissions edited in place, previewed as the game shows them, and who has it. */
export function PermissionGroupPage() {
  const { permissionGroupId } = useParams({
    from: "/app/permissions/$permissionGroupId",
  });
  const group = usePermissionGroupGet(permissionGroupId);

  return (
    <DetailPage
      area="permissions"
      icon={Shield}
      query={group}
      subject={group.data?.data}
      placeholder={placeholderPermissionGroup}
      idOf={({ id }) => id}
    >
      {(view) => <PermissionGroupEditor view={view} />}
    </DetailPage>
  );
}

function PermissionGroupEditor({ view }: { view: PermissionGroupView }) {
  const { t } = useTranslation("web");
  const canWrite = useCan("permissions:write");
  const update = usePermissionGroupUpdate();
  const remove = useDeletePermissionGroup(useLeaveDeleted("/permissions"));
  const validators = {
    chatPrefix: useTextValidator("CHAT_PREFIX"),
    chatSuffix: useTextValidator("CHAT_SUFFIX"),
    nameFormat: useTextValidator("NAME_FORMAT"),
    tabPrefix: useTextValidator("TAB_PREFIX"),
  };

  const { form, ...edits } = useRecordForm({
    view,
    schema: SettingsForm,
    save: (data, { id }) => update.mutateAsync({ id, data }),
    queryKey: getPermissionGroupGetQueryKey(view.id),
    listPath: getPermissionGroupListQueryKey()[0],
  });
  const display = useStore(
    form.store,
    (state) => state.values.settings.display,
  );

  return (
    <RecordEditor
      title={view.settings.name}
      badges={view.settings.defaultGroup ? <DefaultBadge /> : null}
      record={view}
      remove={view.settings.defaultGroup ? undefined : remove}
      {...edits}
      form={form}
      canWrite={canWrite}
      aside={
        <>
          <LookCard>
            <RankLook display={display} />
          </LookCard>
          <HoldersCard rank={view.id} />
          <IdentityCard
            label={t("permissions.form.id")}
            id={view.id}
            hint={t("permissions.detail.idHint")}
          />
        </>
      }
    >
      <Card title={t("permissions.form.basics")}>
        <div className="flex flex-col gap-3">
          <div className="grid grid-cols-[minmax(0,1fr)_var(--container-number-field)] gap-4">
            <form.AppField name="settings.name">
              {(field) => (
                <field.TextField label={t("permissions.form.name")} />
              )}
            </form.AppField>
            <form.AppField name="settings.weight">
              {(field) => (
                <field.NumberField
                  label={t("permissions.form.weight")}
                  hint={t("permissions.form.weightHint")}
                />
              )}
            </form.AppField>
          </div>
          <form.AppField name="settings.defaultGroup">
            {(field) => (
              <field.SwitchField
                label={t("permissions.form.default")}
                description={t("permissions.form.defaultHint")}
                disabled={view.settings.defaultGroup}
              />
            )}
          </form.AppField>
        </div>
      </Card>
      <Card title={t("permissions.form.look")}>
        <div className="flex flex-col gap-3">
          <form.AppField
            name="settings.display.chatPrefix"
            validators={validators.chatPrefix}
          >
            {(field) => (
              <field.TagTextFormField
                field="CHAT_PREFIX"
                label={t("permissions.form.chatPrefix")}
              />
            )}
          </form.AppField>
          <form.AppField
            name="settings.display.nameFormat"
            validators={validators.nameFormat}
          >
            {(field) => (
              <field.TagTextFormField
                field="NAME_FORMAT"
                label={t("permissions.form.nameFormat")}
                hint={t("permissions.form.nameFormatHint")}
              />
            )}
          </form.AppField>
          <form.AppField
            name="settings.display.chatSuffix"
            validators={validators.chatSuffix}
          >
            {(field) => (
              <field.TagTextFormField
                field="CHAT_SUFFIX"
                label={t("permissions.form.chatSuffix")}
              />
            )}
          </form.AppField>
          <form.AppField
            name="settings.display.tabPrefix"
            validators={validators.tabPrefix}
          >
            {(field) => (
              <field.TagTextFormField
                field="TAB_PREFIX"
                label={t("permissions.form.tabPrefix")}
                hint={t("permissions.form.tabPrefixHint")}
              />
            )}
          </form.AppField>
        </div>
      </Card>
      <Card title={t("permissions.form.nodes")}>
        <form.Field
          name="settings.permissions"
          validators={{
            onChange: ({ value }) => {
              const node = invalidNode(value);
              return node && t("permissions.nodes.invalid", { node });
            },
          }}
        >
          {(field) => (
            <PermissionsEditor
              value={field.state.value}
              onChange={field.handleChange}
              disabled={!canWrite}
            />
          )}
        </form.Field>
      </Card>
    </RecordEditor>
  );
}
