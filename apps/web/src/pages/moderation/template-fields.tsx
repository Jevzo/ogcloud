import type { PunishmentTemplateSettings } from "@ogcloud/api-client";
import { useModerationSettingGet } from "@ogcloud/api-client/react";
import { Card, Field, Segmented, Switch } from "@ogcloud/ui";
import { useStore } from "@tanstack/react-form";
import { useRef } from "react";
import { useTranslation } from "react-i18next";
import { withFieldGroup } from "../../form.tsx";
import { useTextValidator } from "../../texts.ts";
import { PUNISHMENT_KINDS, type PunishmentKind } from "./punishment-look.tsx";
import { NETWORK_TEXT, TEXT_FIELD } from "./punishment-text.tsx";
import { areSteps, FIRST_STEP, StepsField } from "./steps-field.tsx";

/** Every setting of a template, in cards; the create page and a template's page share them (D-0210). */
export const TemplateFields = withFieldGroup({
  defaultValues: {} as PunishmentTemplateSettings,
  render: function TemplateFieldsRender({ group }) {
    const { t } = useTranslation("web");
    const { kind, message } = useStore(group.store, (state) => state.values);
    const texts = useModerationSettingGet().data?.data.settings;
    const validator = useTextValidator(TEXT_FIELD[kind]);
    // What a kick, or the network's text, puts aside comes back with the way back.
    const lengths = useRef([FIRST_STEP]);
    const ownText = useRef<string>(undefined);
    const change = (next: PunishmentKind) => {
      group.setFieldValue("kind", next);
      // A kick has no length, and everything else needs one.
      group.setFieldValue("steps", (steps) => {
        if (steps.length > 0) lengths.current = steps;
        return next === "KICK" ? [] : lengths.current;
      });
      ownText.current = undefined;
      // The network's own words for the old kind would be wrong for the new one.
      group.setFieldValue("message", (text) =>
        text != null && text === texts?.[NETWORK_TEXT[kind]]
          ? texts[NETWORK_TEXT[next]]
          : text,
      );
    };
    return (
      <div className="flex flex-col gap-6">
        <Card title={t("moderation.templates.what")}>
          <div className="flex flex-col gap-3">
            <group.AppField
              name="name"
              validators={{
                onChange: ({ value }) =>
                  value.trim() === "" ? t("forms.required") : undefined,
              }}
            >
              {(field) => (
                <field.TextField
                  label={t("moderation.templates.name")}
                  hint={t("moderation.templates.nameHint")}
                />
              )}
            </group.AppField>
            <group.AppField name="kind">
              {(field) => (
                <Field label={t("punishments.columns.kind")}>
                  {(control) => (
                    <Segmented
                      {...control}
                      label={t("punishments.columns.kind")}
                      options={PUNISHMENT_KINDS.map((value) => ({
                        value,
                        label: t(`punishments.kind.${value}`),
                      }))}
                      value={field.state.value}
                      onValueChange={change}
                    />
                  )}
                </Field>
              )}
            </group.AppField>
          </div>
        </Card>
        {kind === "KICK" ? null : (
          <Card title={t("moderation.templates.steps")}>
            <div className="flex flex-col gap-3">
              <p className="text-small text-text-3">
                {t("moderation.templates.stepsHint")}
              </p>
              <group.AppField
                name="steps"
                validators={{
                  onChange: ({ value }) =>
                    areSteps(value)
                      ? undefined
                      : t("punishments.length.missing"),
                }}
              >
                {() => <StepsField />}
              </group.AppField>
            </div>
          </Card>
        )}
        <Card title={t("moderation.templates.text")}>
          <div className="flex flex-col gap-3">
            <Switch
              label={t("moderation.templates.own")}
              description={t(`moderation.templates.ownHint.${kind}`)}
              checked={message != null}
              onCheckedChange={(own) => {
                if (!own) ownText.current = message ?? undefined;
                group.setFieldValue(
                  "message",
                  // One's own starts from what players read anyway.
                  own
                    ? (ownText.current ?? texts?.[NETWORK_TEXT[kind]] ?? "")
                    : null,
                );
              }}
            />
            {message == null ? null : (
              <group.AppField
                // Another kind has other placeholders, so its text is checked anew.
                key={kind}
                name="message"
                validators={{
                  onChange: ({ value }) =>
                    value?.trim() === "" ? t("forms.required") : undefined,
                  onChangeAsyncDebounceMs: validator.onChangeAsyncDebounceMs,
                  onChangeAsync: ({ value }) =>
                    value == null
                      ? undefined
                      : validator.onChangeAsync({ value }),
                }}
              >
                {(field) => (
                  <field.TagTextFormField
                    multiline
                    field={TEXT_FIELD[kind]}
                    label={t(`moderation.texts.${kind}`)}
                  />
                )}
              </group.AppField>
            )}
          </div>
        </Card>
      </div>
    );
  },
});
