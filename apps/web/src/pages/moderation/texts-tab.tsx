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
import { Card } from "@ogcloud/ui";
import { useStore } from "@tanstack/react-form";
import { useEffect } from "react";
import { useTranslation } from "react-i18next";
import { WhenLoaded } from "../../detail-page.tsx";
import { EditorForm, useRecordForm } from "../../editing.tsx";
import { loadFailure } from "../../errors.ts";
import { filledIn, settingsSchema } from "../../form.tsx";
import { LoadFailed } from "../../load-failed.tsx";
import { Look, LookCard } from "../../look-card.tsx";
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

interface ChangedProps {
  /** Tells the page whether something here is not saved yet, which its tab then says. */
  onChanged: (changed: boolean) => void;
}

/** What the punished read unless their template says it otherwise, what muted players cannot use, and what for one reports. */
export function TextsTab({ onChanged }: ChangedProps) {
  const { t } = useTranslation("web");
  const settings = useModerationSettingGet();
  const failure = loadFailure(settings, t);
  const view = settings.data?.data;
  if (view === undefined && failure !== undefined)
    return <LoadFailed failure={failure} />;
  return (
    <WhenLoaded subject={view} placeholder={placeholderModeration}>
      {(loaded) => <TextsEditor view={loaded} onChanged={onChanged} />}
    </WhenLoaded>
  );
}

function TextsEditor({
  view,
  onChanged,
}: ChangedProps & { view: ModerationSettingsView }) {
  const { t } = useTranslation("web");
  const canWrite = useCan("moderation:configure");
  const update = useModerationSettingUpdate();
  const { form, ...edits } = useRecordForm({
    view,
    schema: SettingsForm,
    save: (data) => update.mutateAsync({ data }),
    queryKey: getModerationSettingGetQueryKey(),
    listPath: getNetworkGetQueryKey()[0],
  });
  const validators = {
    MUTE: useTextValidator(TEXT_FIELD.MUTE),
    KICK: useTextValidator(TEXT_FIELD.KICK),
    BAN: useTextValidator(TEXT_FIELD.BAN),
  };
  const permanent = useTextValidator("PERMANENT_TEXT");
  const settings = useStore(form.store, (state) => state.values.settings);
  const changed = edits.changes > 0;
  useEffect(() => onChanged(changed), [onChanged, changed]);

  return (
    <EditorForm
      {...edits}
      form={form}
      canWrite={canWrite}
      aside={
        <LookCard>
          <Look>
            {(client) =>
              PUNISHMENT_KINDS.map((kind) => (
                <PunishmentText
                  key={kind}
                  kind={kind}
                  text={settings[NETWORK_TEXT[kind]]}
                  client={client}
                />
              ))
            }
          </Look>
        </LookCard>
      }
    >
      <Card title={t("moderation.texts.title")}>
        <div className="flex flex-col gap-3">
          {PUNISHMENT_KINDS.map((kind) => (
            <form.AppField
              key={kind}
              name={`settings.${NETWORK_TEXT[kind]}`}
              validators={{ ...validators[kind], ...filledIn(t) }}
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
            validators={{ ...permanent, ...filledIn(t) }}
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
