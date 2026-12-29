import type {
  PunishmentTemplateSettings,
  PunishmentTemplateView,
} from "@ogcloud/api-client";
import {
  getChatRuleListQueryKey,
  getPunishmentTemplateListQueryKey,
  useModerationSettingGet,
  usePunishmentTemplateDelete,
} from "@ogcloud/api-client/react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { type Client, ClientSwitch } from "../../client-switch.tsx";
import { TYPING_PAUSE_MS, useDebounced } from "../../debounce.ts";
import { useDeleteRecord } from "../../delete-action.tsx";
import { useLengthText } from "./punishment-look.tsx";
import { NETWORK_TEXT, PunishmentText } from "./punishment-text.tsx";

/** A template's lengths in order, "1 hour, 1 day, then 7 days"; a dash for a kick, which has none. */
export function useStepsText(): (
  settings: Pick<PunishmentTemplateSettings, "steps">,
) => string {
  const { t, i18n } = useTranslation("web");
  const lengthText = useLengthText();
  return ({ steps }) => {
    const lengths = steps.map(({ durationSeconds }) =>
      lengthText(durationSeconds),
    );
    const last = lengths.at(-1);
    if (last === undefined) return "—";
    if (lengths.length === 1) return last;
    const list = new Intl.ListFormat(i18n.language, {
      type: "unit",
      style: "short",
    });
    return t("moderation.templates.lengths", {
      first: list.format(lengths.slice(0, -1)),
      last,
    });
  };
}

/** What players read by a template: its own text, or the network's for its kind, for its name as the reason. */
export function TemplateText({
  settings: { name, kind, message },
}: {
  settings: PunishmentTemplateSettings;
}) {
  const settings = useModerationSettingGet();
  const reason = useDebounced(name.trim(), TYPING_PAUSE_MS);
  const [client, setClient] = useState<Client>("modern");
  const text =
    message ?? settings.data?.data.settings[NETWORK_TEXT[kind]] ?? "";
  return (
    <div className="flex flex-col gap-3">
      <ClientSwitch value={client} onValueChange={setClient} />
      <PunishmentText
        kind={kind}
        text={text}
        client={client}
        {...(reason === "" ? {} : { values: { reason } })}
      />
    </div>
  );
}

/** Deleting a template leaves the punishments given by it as they are; chat rules punish by it no longer. */
export function useDeleteTemplate(onDeleted?: () => void) {
  const { t } = useTranslation("web");
  const remove = usePunishmentTemplateDelete();
  return useDeleteRecord<PunishmentTemplateView>({
    label: t("moderation.templates.delete.action"),
    title: t("moderation.templates.delete.title"),
    description: t("moderation.templates.delete.description"),
    done: t("moderation.templates.delete.done"),
    typedName: ({ settings }) => settings.name,
    remove: ({ id }) => remove.mutateAsync({ id }),
    listPath: getPunishmentTemplateListQueryKey()[0],
    mentionedUnder: getChatRuleListQueryKey()[0],
    onDeleted,
  });
}
