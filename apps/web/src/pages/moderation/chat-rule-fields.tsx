import type {
  ChatRuleSettings,
  RulePunishmentSettings,
} from "@ogcloud/api-client";
import { usePunishmentTemplateList } from "@ogcloud/api-client/react";
import {
  chatRuleUpdateBodySettingsAllowedAddressesItemRegExp as ADDRESS,
  chatRuleUpdateBodySettingsWordsItemMax as LONGEST_WORD,
  chatRuleUpdateBodySettingsAllowedAddressesMax as MOST_ADDRESSES,
  chatRuleUpdateBodySettingsWordsMax as MOST_WORDS,
  chatRuleUpdateBodySettingsWordsItemRegExp as WORD,
} from "@ogcloud/api-client/zod";
import { Card, cn, linkLook, Switch } from "@ogcloud/ui";
import { useStore } from "@tanstack/react-form";
import { Link } from "@tanstack/react-router";
import type { TFunction } from "i18next";
import { useRef } from "react";
import { useTranslation } from "react-i18next";
import { messageOf } from "../../errors.ts";
import { filledIn, withFieldGroup } from "../../form.tsx";
import { useCan } from "../../permissions.ts";
import { type ChatRuleKind, RULE_KINDS } from "./chat-rule-look.tsx";
import { asLines, ListField, linesIn, listProblem } from "./list-field.tsx";

/** What a rule needs hangs on its kind; the API ignores the rest and leaves it empty. */
type KindSettings = Pick<
  ChatRuleSettings,
  | "words"
  | "allowedAddresses"
  | "repeatSeconds"
  | "capitalPercent"
  | "capitalLetters"
>;
const NONE: KindSettings = {
  words: [],
  allowedAddresses: [],
  repeatSeconds: null,
  capitalPercent: null,
  capitalLetters: null,
};
const FIRST: Record<ChatRuleKind, Partial<KindSettings>> = {
  WORDS: { words: [] },
  LINKS: { allowedAddresses: [] },
  REPEATS: { repeatSeconds: 30 },
  CAPITALS: { capitalPercent: 70, capitalLetters: 8 },
};
/** Which template fits is the owner's choice, so none is chosen for them. */
const FIRST_PUNISHMENT: RulePunishmentSettings = {
  templateId: "",
  hits: 3,
  withinMinutes: 10,
};

export const NEW_CHAT_RULE: ChatRuleSettings = {
  ...NONE,
  name: "",
  enabled: true,
  kind: "WORDS",
  punishment: null,
};

const pick = (settings: KindSettings, kind: ChatRuleKind) =>
  Object.fromEntries(
    Object.keys(FIRST[kind]).map((key) => [
      key,
      settings[key as keyof KindSettings],
    ]),
  ) as Partial<KindSettings>;

/** The addresses in a text, however they are parted; what stands around the name is left out. */
const addressesIn = (text: string): string[] => [
  ...new Set(
    text
      .split(/[\s,]+/)
      .map((address) =>
        address
          .toLowerCase()
          .replace(/^https?:\/\//, "")
          .replace(/\/.*$/, ""),
      )
      .filter((address) => address !== ""),
  ),
];

function addressesProblem(
  addresses: readonly string[],
  t: TFunction<"web">,
): string | undefined {
  const wrong = addresses.find((address) => !ADDRESS.test(address));
  return wrong === undefined
    ? listProblem(
        addresses,
        { longest: Number.POSITIVE_INFINITY, most: MOST_ADDRESSES },
        t,
      )
    : t("chatRules.noAddress", { address: wrong });
}

function wordsProblem(
  words: readonly string[],
  t: TFunction<"web">,
): string | undefined {
  if (words.length === 0) return t("forms.required");
  const long = listProblem(
    words,
    { longest: LONGEST_WORD, most: MOST_WORDS },
    t,
  );
  if (long !== undefined) return long;
  const wrong = words.find((word) => !WORD.test(word));
  return wrong === undefined
    ? undefined
    : t("chatRules.noWord", { word: wrong });
}

/** Every setting of a chat rule, in cards; the create page and a rule's page share them (D-0210). */
export const ChatRuleFields = withFieldGroup({
  defaultValues: {} as ChatRuleSettings,
  render: function ChatRuleFieldsRender({ group }) {
    const { t } = useTranslation("web");
    const settings = useStore(group.store, (state) => state.values);
    const { kind, punishment } = settings;
    const canConfigure = useCan("moderation:configure");
    const templates = usePunishmentTemplateList();
    const choices = (templates.data?.data ?? []).map((template) => ({
      value: template.id,
      label: template.settings.name,
    }));
    const failure =
      templates.error === null ? undefined : messageOf(templates.error, t);
    const canPunish = punishment != null || choices.length > 0;
    const needsTemplate =
      !canPunish && !templates.isPending && failure === undefined;
    // What another kind, or no punishment, puts aside comes back with the way back.
    const aside = useRef<Partial<Record<ChatRuleKind, Partial<KindSettings>>>>(
      {},
    );
    const lastPunishment = useRef<RulePunishmentSettings>(undefined);
    const change = (next: ChatRuleKind) => {
      aside.current[kind] = pick(settings, kind);
      group.setFieldValue("kind", next);
      const wanted = {
        ...NONE,
        ...FIRST[next],
        ...aside.current[next],
      };
      group.setFieldValue("words", wanted.words);
      group.setFieldValue("allowedAddresses", wanted.allowedAddresses);
      group.setFieldValue("repeatSeconds", wanted.repeatSeconds);
      group.setFieldValue("capitalPercent", wanted.capitalPercent);
      group.setFieldValue("capitalLetters", wanted.capitalLetters);
    };
    return (
      <div className="flex flex-col gap-6">
        <Card title={t("chatRules.rule")}>
          <div className="flex flex-col gap-3">
            <group.AppField name="name" validators={filledIn(t)}>
              {(field) => (
                <field.TextField
                  label={t("chatRules.name")}
                  hint={t("chatRules.nameHint")}
                />
              )}
            </group.AppField>
            <group.AppField name="kind">
              {(field) => (
                <field.SegmentedField
                  label={t("chatRules.columns.kind")}
                  options={RULE_KINDS.map((value) => ({
                    value,
                    label: t(`chatRules.kind.${value}`),
                  }))}
                  onChange={change}
                />
              )}
            </group.AppField>
            <group.AppField name="enabled">
              {(field) => (
                <field.SwitchField
                  label={t("chatRules.enabled")}
                  description={t("chatRules.enabledHint")}
                />
              )}
            </group.AppField>
          </div>
        </Card>
        {kind === "WORDS" ? (
          <Card title={t("chatRules.kind.WORDS")}>
            <group.AppField
              name="words"
              validators={{
                onChange: ({ value }) => wordsProblem(value, t),
              }}
            >
              {() => (
                <ListField
                  label={t("chatRules.wordsLabel")}
                  hint={t("chatRules.wordsHint")}
                  read={linesIn}
                  write={asLines}
                />
              )}
            </group.AppField>
          </Card>
        ) : null}
        {kind === "LINKS" ? (
          <Card title={t("chatRules.kind.LINKS")}>
            <group.AppField
              name="allowedAddresses"
              validators={{
                onChange: ({ value }) => addressesProblem(value, t),
              }}
            >
              {() => (
                <ListField
                  label={t("chatRules.allowed")}
                  hint={t("chatRules.allowedHint")}
                  mono
                  read={addressesIn}
                  write={asLines}
                />
              )}
            </group.AppField>
          </Card>
        ) : null}
        {kind === "REPEATS" ? (
          <Card title={t("chatRules.kind.REPEATS")}>
            <group.AppField name="repeatSeconds">
              {(field) => (
                <field.NumberField
                  label={t("chatRules.repeatSeconds")}
                  hint={t("chatRules.repeatSecondsHint")}
                  suffix={t("chatRules.repeatSecondsUnit")}
                />
              )}
            </group.AppField>
          </Card>
        ) : null}
        {kind === "CAPITALS" ? (
          <Card title={t("chatRules.kind.CAPITALS")}>
            <div className="grid grid-cols-2 gap-3">
              <group.AppField name="capitalPercent">
                {(field) => (
                  <field.NumberField
                    label={t("chatRules.capitalPercent")}
                    suffix="%"
                  />
                )}
              </group.AppField>
              <group.AppField name="capitalLetters">
                {(field) => (
                  <field.NumberField
                    label={t("chatRules.capitalLetters")}
                    hint={t("chatRules.capitalLettersHint")}
                    suffix={t("chatRules.capitalLettersUnit")}
                  />
                )}
              </group.AppField>
            </div>
          </Card>
        ) : null}
        <Card title={t("chatRules.punishment.title")}>
          <div className="flex flex-col gap-3">
            <Switch
              label={t("chatRules.punishment.own")}
              description={
                needsTemplate
                  ? t("chatRules.punishment.noTemplates")
                  : ((canPunish ? undefined : failure) ??
                    t("chatRules.punishment.ownHint"))
              }
              disabled={!canPunish}
              checked={punishment != null}
              onCheckedChange={(own) => {
                if (punishment != null) lastPunishment.current = punishment;
                group.setFieldValue(
                  "punishment",
                  own ? (lastPunishment.current ?? FIRST_PUNISHMENT) : null,
                );
              }}
            />
            {needsTemplate && canConfigure ? (
              <Link
                to="/moderation/templates/new"
                className={cn(linkLook, "self-start")}
              >
                {t("moderation.templates.create")}
              </Link>
            ) : null}
            {punishment == null ? null : (
              <div className="grid grid-cols-[minmax(0,2fr)_minmax(0,1fr)_minmax(0,1fr)] gap-3">
                <group.AppField name="punishment.templateId">
                  {(field) => (
                    <field.SelectField
                      label={t("chatRules.punishment.template")}
                      placeholder={t("chatRules.punishment.choose")}
                      hint={failure}
                      unlisted="…"
                      options={choices}
                    />
                  )}
                </group.AppField>
                <group.AppField name="punishment.hits">
                  {(field) => (
                    <field.NumberField
                      label={t("chatRules.punishment.hits")}
                      suffix={t("chatRules.punishment.hitsUnit")}
                    />
                  )}
                </group.AppField>
                <group.AppField name="punishment.withinMinutes">
                  {(field) => (
                    <field.NumberField
                      label={t("chatRules.punishment.minutes")}
                      suffix={t("chatRules.punishment.minutesUnit")}
                    />
                  )}
                </group.AppField>
              </div>
            )}
          </div>
        </Card>
      </div>
    );
  },
});
