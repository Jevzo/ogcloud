import type { ChatRuleSettings, ChatRuleView } from "@ogcloud/api-client";
import {
  getChatRuleGetQueryKey,
  getChatRuleListQueryKey,
  useChatRuleGet,
  useChatRuleUpdate,
} from "@ogcloud/api-client/react";
import { ChatRuleUpdateBody } from "@ogcloud/api-client/zod";
import { useStore } from "@tanstack/react-form";
import { useParams } from "@tanstack/react-router";
import { MessageSquareOff } from "lucide-react";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailPage } from "../../detail-page.tsx";
import {
  EditorForm,
  EditorPage,
  RecordHeader,
  useDetailSave,
} from "../../editing.tsx";
import { settingsSchema, useViewSettingsForm } from "../../form.tsx";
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
  const outcome = useDetailSave<ChatRuleView>(
    getChatRuleGetQueryKey(view.id),
    getChatRuleListQueryKey()[0],
  );
  const remove = useDeleteChatRule(
    useLeaveDeleted("/moderation", { section: "rules" }),
  );
  const { form, ...edits } = useViewSettingsForm({
    view,
    schema: SettingsForm,
    save: (data, { id }) => update.mutateAsync({ id, data }),
    ...outcome,
  });
  const settings = useStore(form.store, (state) => state.values.settings);
  return (
    <EditorPage>
      <RecordHeader
        title={view.settings.name}
        remove={canWrite ? remove.itemFor(view) : undefined}
      />
      <EditorForm
        {...edits}
        form={form}
        canWrite={canWrite}
        aside={canWrite ? <TryRuleCard settings={settings} /> : null}
      >
        <ChatRuleFields form={form} fields="settings" />
      </EditorForm>
      {remove.dialog}
    </EditorPage>
  );
}
