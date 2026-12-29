import type {
  ModerationSettingsFields,
  ModerationSettingsView,
} from "@ogcloud/api-client";
import {
  getModerationSettingGetQueryKey,
  getNetworkGetQueryKey,
  useModerationSettingGet,
  useModerationSettingUpdate,
} from "@ogcloud/api-client/react";
import { ModerationSettingUpdateBody } from "@ogcloud/api-client/zod";
import { Card, Loading } from "@ogcloud/ui";
import { useStore } from "@tanstack/react-form";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { type Client, ClientSwitch } from "../../client-switch.tsx";
import { EditorForm, useDetailSave } from "../../editing.tsx";
import { loadFailure } from "../../errors.ts";
import { settingsSchema, useViewSettingsForm } from "../../form.tsx";
import { LoadFailed } from "../../load-failed.tsx";
import { LookCard } from "../../look-card.tsx";
import { useCan } from "../../permissions.ts";
import { placeholderModeration } from "../../placeholders.ts";
import { useTextValidator } from "../../texts.ts";
import { CommandsField, invalidCommand } from "./commands-field.tsx";
import { PUNISHMENT_KINDS } from "./punishment-look.tsx";
import {
  NETWORK_TEXT,
  PunishmentText,
  TEXT_FIELD,
} from "./punishment-text.tsx";
import { ReasonsField, reasonsProblem } from "./reasons-field.tsx";

const SettingsForm = settingsSchema<ModerationSettingsFields>(
  ModerationSettingUpdateBody,
);

/** What the punished read unless their template says it otherwise, what muted players cannot use, and what for one reports. */
export function TextsTab() {
  const { t } = useTranslation("web");
  const settings = useModerationSettingGet();
  const failure = loadFailure(settings, t);
  const view = settings.data?.data;
  if (view === undefined && failure !== undefined)
    return <LoadFailed failure={failure} />;
  // A new key when the data arrives, so the form starts from it rather than from the placeholder.
  return (
    <Loading when={view === undefined}>
      <TextsEditor
        key={view === undefined ? "loading" : "loaded"}
        view={view ?? placeholderModeration}
      />
    </Loading>
  );
}

function TextsEditor({ view }: { view: ModerationSettingsView }) {
  const { t } = useTranslation("web");
  const canWrite = useCan("moderation:configure");
  const update = useModerationSettingUpdate();
  const outcome = useDetailSave<ModerationSettingsView>(
    getModerationSettingGetQueryKey(),
    getNetworkGetQueryKey()[0],
  );
  const { form, ...edits } = useViewSettingsForm({
    view,
    schema: SettingsForm,
    save: (data) => update.mutateAsync({ data }),
    ...outcome,
  });
  const validators = {
    MUTE: useTextValidator(TEXT_FIELD.MUTE),
    KICK: useTextValidator(TEXT_FIELD.KICK),
    BAN: useTextValidator(TEXT_FIELD.BAN),
  };
  const permanent = useTextValidator("PERMANENT_TEXT");
  const settings = useStore(form.store, (state) => state.values.settings);
  const [client, setClient] = useState<Client>("modern");
  const required = ({ value }: { value: string }) =>
    value.trim() === "" ? t("forms.required") : undefined;

  return (
    <EditorForm
      {...edits}
      form={form}
      canWrite={canWrite}
      aside={
        <LookCard>
          <div className="flex flex-col gap-3">
            <ClientSwitch value={client} onValueChange={setClient} />
            {PUNISHMENT_KINDS.map((kind) => (
              <PunishmentText
                key={kind}
                kind={kind}
                text={settings[NETWORK_TEXT[kind]]}
                client={client}
              />
            ))}
          </div>
        </LookCard>
      }
    >
      <Card title={t("moderation.texts.title")}>
        <div className="flex flex-col gap-3">
          {PUNISHMENT_KINDS.map((kind) => (
            <form.AppField
              key={kind}
              name={`settings.${NETWORK_TEXT[kind]}`}
              validators={{ ...validators[kind], onChange: required }}
            >
              {(field) => (
                <field.TagTextFormField
                  multiline
                  field={TEXT_FIELD[kind]}
                  label={t(`moderation.texts.${kind}`)}
                />
              )}
            </form.AppField>
          ))}
          <form.AppField
            name="settings.permanentText"
            validators={{ ...permanent, onChange: required }}
          >
            {(field) => (
              <field.TagTextFormField
                field="PERMANENT_TEXT"
                label={t("moderation.texts.permanent")}
                hint={t("moderation.texts.permanentHint")}
              />
            )}
          </form.AppField>
        </div>
      </Card>
      <Card title={t("moderation.texts.commandsTitle")}>
        <form.AppField
          name="settings.mutedCommands"
          validators={{
            onChange: ({ value }) => {
              const command = invalidCommand(value);
              return command === undefined
                ? undefined
                : t("moderation.texts.noCommand", { command });
            },
          }}
        >
          {() => <CommandsField />}
        </form.AppField>
      </Card>
      <Card title={t("moderation.reports.title")}>
        <form.AppField
          name="settings.reportReasons"
          validators={{ onChange: ({ value }) => reasonsProblem(value, t) }}
        >
          {() => <ReasonsField />}
        </form.AppField>
      </Card>
    </EditorForm>
  );
}
