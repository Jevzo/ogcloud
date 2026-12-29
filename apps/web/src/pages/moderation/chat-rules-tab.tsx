import type { ChatRuleView } from "@ogcloud/api-client";
import { useChatRuleList } from "@ogcloud/api-client/react";
import { columnsFor } from "@ogcloud/ui";
import { Link, useNavigate } from "@tanstack/react-router";
import { MessageSquareOff } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { RECORD_LINK } from "../../columns.tsx";
import { DetailRow } from "../../details.tsx";
import { placeholderChatRule } from "../../placeholders.ts";
import {
  RuleKindBadge,
  RuleStateBadge,
  useDeleteChatRule,
  useRulePunishmentText,
  useRuleText,
} from "./chat-rule-look.tsx";
import { RecordsTab } from "./records-tab.tsx";

const columns = columnsFor<ChatRuleView>();

/** What nobody may write, and what it costs whoever keeps trying (D-0366). */
export function ChatRulesTab() {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const rules = useChatRuleList();
  const remove = useDeleteChatRule();
  const ruleText = useRuleText();
  const punishmentText = useRulePunishmentText();
  const open = (ruleId: string) =>
    void navigate({ to: "/moderation/rules/$ruleId", params: { ruleId } });

  const ruleColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor("settings.name", {
          header: () => t("chatRules.columns.name"),
          meta: { text: "short" },
          cell: ({ row: { original } }) => (
            <Link
              to="/moderation/rules/$ruleId"
              params={{ ruleId: original.id }}
              className={RECORD_LINK}
            >
              {original.settings.name}
            </Link>
          ),
        }),
        columns.accessor("settings.enabled", {
          header: () => t("chatRules.columns.state"),
          cell: (cell) => <RuleStateBadge enabled={cell.getValue()} />,
        }),
        columns.accessor("settings.kind", {
          header: () => t("chatRules.columns.kind"),
          cell: (cell) => <RuleKindBadge kind={cell.getValue()} />,
        }),
        columns.accessor((row) => ruleText(row.settings), {
          id: "what",
          header: () => t("chatRules.columns.what"),
          meta: { text: "rest" },
          enableSorting: false,
        }),
        columns.accessor((row) => punishmentText(row.settings), {
          id: "punishment",
          header: () => t("chatRules.columns.punishment"),
          meta: { text: "short" },
          enableSorting: false,
        }),
      ]),
    [t, ruleText, punishmentText],
  );

  return (
    <RecordsTab
      label={t("moderation.tabs.rules")}
      icon={MessageSquareOff}
      records={rules}
      columns={ruleColumns}
      placeholder={placeholderChatRule}
      empty={t("chatRules.empty")}
      emptyDescription={t("chatRules.emptyDescription")}
      remove={remove}
      onOpenPage={open}
      badges={({ settings }) => (
        <>
          <RuleKindBadge kind={settings.kind} />
          <RuleStateBadge enabled={settings.enabled} />
        </>
      )}
    >
      {({ settings }) => (
        <>
          <DetailRow label={t("chatRules.columns.what")}>
            {ruleText(settings)}
          </DetailRow>
          <DetailRow label={t("chatRules.columns.punishment")}>
            {punishmentText(settings)}
          </DetailRow>
        </>
      )}
    </RecordsTab>
  );
}
