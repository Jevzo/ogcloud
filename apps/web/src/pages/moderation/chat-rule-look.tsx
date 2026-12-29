import {
  type ChatRuleSettings,
  ChatRuleSettingsKind,
  type ChatRuleView,
} from "@ogcloud/api-client";
import {
  getChatRuleListQueryKey,
  useChatRuleDelete,
  usePunishmentTemplateList,
} from "@ogcloud/api-client/react";
import { Badge } from "@ogcloud/ui";
import {
  CaseUpper,
  CircleCheck,
  CircleDashed,
  Link2,
  type LucideIcon,
  Repeat,
  WholeWord,
} from "lucide-react";
import { useCallback } from "react";
import { useTranslation } from "react-i18next";
import { useDeleteRecord } from "../../delete-action.tsx";
import { useFormat } from "../../format.ts";

export type ChatRuleKind = ChatRuleSettingsKind;
export const RULE_KINDS = Object.values(ChatRuleSettingsKind);

const KIND_ICON: Record<ChatRuleKind, LucideIcon> = {
  WORDS: WholeWord,
  LINKS: Link2,
  REPEATS: Repeat,
  CAPITALS: CaseUpper,
};
const MINUTE_SECONDS = 60;

export function RuleKindBadge({ kind }: { kind: ChatRuleKind }) {
  const { t } = useTranslation("web");
  return (
    <Badge tone="neutral" icon={KIND_ICON[kind]}>
      {t(`chatRules.kind.${kind}`)}
    </Badge>
  );
}

export function RuleStateBadge({ enabled }: { enabled: boolean }) {
  const { t } = useTranslation("web");
  return enabled ? (
    <Badge tone="success" icon={CircleCheck}>
      {t("chatRules.state.on")}
    </Badge>
  ) : (
    <Badge tone="neutral" icon={CircleDashed}>
      {t("chatRules.state.off")}
    </Badge>
  );
}

/** What exactly a rule holds back, in one line. */
export function useRuleText(): (settings: ChatRuleSettings) => string {
  const { t } = useTranslation("web");
  const format = useFormat();
  return useCallback(
    (settings) => {
      switch (settings.kind) {
        case "WORDS":
          return settings.words.join(", ");
        case "LINKS":
          return settings.allowedAddresses.length === 0
            ? t("chatRules.what.links")
            : t("chatRules.what.linksBut", {
                addresses: settings.allowedAddresses.join(", "),
              });
        case "REPEATS":
          return t("chatRules.what.repeats", {
            time: format.duration(settings.repeatSeconds ?? 0),
          });
        case "CAPITALS":
          return t("chatRules.what.capitals", {
            percent: settings.capitalPercent,
            letters: settings.capitalLetters,
          });
      }
    },
    [t, format],
  );
}

/** What it costs to keep trying, "Spam after 3 messages in 10 minutes". */
export function useRulePunishmentText(): (
  settings: ChatRuleSettings,
) => string {
  const { t } = useTranslation("web");
  const format = useFormat();
  const templates = usePunishmentTemplateList().data?.data;
  return useCallback(
    ({ punishment }) =>
      punishment == null
        ? t("chatRules.punishment.none")
        : t("chatRules.punishment.after", {
            template:
              templates?.find(({ id }) => id === punishment.templateId)
                ?.settings.name ?? "…",
            count: punishment.hits,
            time: format.duration(punishment.withinMinutes * MINUTE_SECONDS),
          }),
    [t, format, templates],
  );
}

/** Deleting a rule leaves the cases and punishments it led to as they are. */
export function useDeleteChatRule(onDeleted?: () => void) {
  const { t } = useTranslation("web");
  const remove = useChatRuleDelete();
  return useDeleteRecord<ChatRuleView>({
    label: t("chatRules.delete.action"),
    title: t("chatRules.delete.title"),
    description: t("chatRules.delete.description"),
    done: t("chatRules.delete.done"),
    typedName: ({ settings }) => settings.name,
    remove: ({ id }) => remove.mutateAsync({ id }),
    listPath: getChatRuleListQueryKey()[0],
    onDeleted,
  });
}
