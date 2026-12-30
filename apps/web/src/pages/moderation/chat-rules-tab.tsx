import type { ChatRuleView } from "@ogcloud/api-client";
import { useChatRuleList } from "@ogcloud/api-client/react";
import { Card, columnsFor } from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { MessageSquareOff } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { DetailRow } from "../../details.tsx";
import { RECORD_LINK } from "../../links.tsx";
import { inFull } from "../../paged.ts";
import { placeholderChatRule } from "../../placeholders.ts";
import { RecordTable } from "../../record-list.tsx";
import {
  RuleKindBadge,
  RuleStateBadge,
  useDeleteChatRule,
  useRulePunishmentText,
  useRuleText,
} from "./chat-rule-look.tsx";
import type { SettingsTabProps } from "./moderation-page.tsx";

const columns = columnsFor<ChatRuleView>();

/** What nobody may write, and what it costs whoever keeps trying (D-0366). */
export function ChatRulesTab({ createButton, canConfigure }: SettingsTabProps) {
  const { t } = useTranslation("web");
  const rules = useChatRuleList();
  const remove = useDeleteChatRule();
  const ruleText = useRuleText();
  const punishmentText = useRulePunishmentText();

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
          // A sentence around the template's name, so it needs more than a `short` column gives.
          cell: (cell) => (
            <span title={cell.getValue()} className="block max-w-72 truncate">
              {cell.getValue()}
            </span>
          ),
          enableSorting: false,
        }),
      ]),
    [t, ruleText, punishmentText],
  );

  return (
    <Card flush>
      <RecordTable
        label={t("moderation.tabs.rules")}
        list={inFull(rules)}
        columns={ruleColumns}
        getRowId={({ id }) => id}
        placeholder={placeholderChatRule}
        empty={{
          icon: MessageSquareOff,
          title: t("chatRules.empty"),
          description: t("chatRules.emptyDescription"),
          action: createButton,
        }}
        page={({ id }) => ({
          to: "/moderation/rules/$ruleId",
          params: { ruleId: id },
        })}
        remove={canConfigure ? remove : undefined}
        drawer={({ settings }) => ({
          title: settings.name,
          badges: (
            <>
              <RuleKindBadge kind={settings.kind} />
              <RuleStateBadge enabled={settings.enabled} />
            </>
          ),
          facts: (
            <>
              <DetailRow label={t("chatRules.columns.what")}>
                {ruleText(settings)}
              </DetailRow>
              <DetailRow label={t("chatRules.columns.punishment")}>
                {punishmentText(settings)}
              </DetailRow>
            </>
          ),
        })}
      />
    </Card>
  );
}
