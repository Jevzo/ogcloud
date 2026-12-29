import type { ChatRuleSettings, ChatRuleView } from "@ogcloud/api-client";
import {
  getChatRuleGetQueryKey,
  getChatRuleListQueryKey,
  useChatRuleGet,
  useChatRuleUpdate,
} from "@ogcloud/api-client/react";
import { ChatRuleUpdateBody } from "@ogcloud/api-client/zod";
import { useParams } from "@tanstack/react-router";
import { MessageSquareOff } from "lucide-react";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailPage } from "../../detail-page.tsx";
import { RecordEditor, useRecordForm } from "../../editing.tsx";
import { settingsSchema } from "../../form.tsx";
import { CHAT_RULE_LIST } from "../../navigation.ts";
import { useCan } from "../../permissions.ts";
import { placeholderChatRule } from "../../placeholders.ts";
import { ChatRuleFields } from "./chat-rule-fields.tsx";
import { useDeleteChatRule } from "./chat-rule-look.tsx";
import { TryRuleCard } from "./try-rule-card.tsx";

const SettingsForm = settingsSchema<ChatRuleSettings>(ChatRuleUpdateBody);

/** One chat rule's page, edited in place; servers follow a save at once. */
export function ChatRulePage() {
  const { ruleId } = useParams({ from: "/app/moderation/rules/$ruleId" });
  const rule = useChatRuleGet(ruleId);
  return (
    <DetailPage
      area="chatRules"
      icon={MessageSquareOff}
      query={rule}
      subject={rule.data?.data}
      placeholder={placeholderChatRule}
      idOf={({ id }) => id}
    >
      {(view) => <RuleEditor view={view} />}
    </DetailPage>
  );
}

function RuleEditor({ view }: { view: ChatRuleView }) {
  const canWrite = useCan("moderation:configure");
  const update = useChatRuleUpdate();
  const remove = useDeleteChatRule(
    useLeaveDeleted(CHAT_RULE_LIST.to, CHAT_RULE_LIST.search),
  );
  const { form, ...edits } = useRecordForm({
    view,
    schema: SettingsForm,
    save: (data, { id }) => update.mutateAsync({ id, data }),
    queryKey: getChatRuleGetQueryKey(view.id),
    listPath: getChatRuleListQueryKey()[0],
  });
  return (
    <RecordEditor
      title={view.settings.name}
      record={view}
      remove={remove}
      {...edits}
      form={form}
      canWrite={canWrite}
      aside={
        canWrite ? (
          <form.Subscribe selector={(state) => state.values.settings}>
            {(settings) => <TryRuleCard settings={settings} />}
          </form.Subscribe>
        ) : null
      }
    >
      <ChatRuleFields form={form} fields="settings" />
    </RecordEditor>
  );
}
