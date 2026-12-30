import type { ChatRuleSettings } from "@ogcloud/api-client";
import {
  getChatRuleListQueryKey,
  useChatRuleCreate,
} from "@ogcloud/api-client/react";
import { ChatRuleCreateBody } from "@ogcloud/api-client/zod";
import { useStore } from "@tanstack/react-form";
import { useNavigate } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { CreatePage, useCreateForm } from "../../editing.tsx";
import { contractSchema } from "../../form.tsx";
import { CHAT_RULE_LIST } from "../../navigation.ts";
import { ChatRuleFields, NEW_CHAT_RULE } from "./chat-rule-fields.tsx";
import { TryRuleCard } from "./try-rule-card.tsx";

const CreateForm = contractSchema<{ settings: ChatRuleSettings }>(
  ChatRuleCreateBody,
);

/** One more thing nobody may write. */
export function ChatRuleCreatePage() {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const { mutateAsync } = useChatRuleCreate();
  const { form, ...state } = useCreateForm({
    empty: NEW_CHAT_RULE,
    schema: CreateForm,
    create: (settings) => mutateAsync({ data: { settings } }),
    listPath: getChatRuleListQueryKey()[0],
    done: ({ data }) => t("editing.created", { name: data.settings.name }),
    onCreated: ({ data: { id } }) =>
      void navigate({
        to: "/moderation/rules/$ruleId",
        params: { ruleId: id },
        ignoreBlocker: true,
      }),
  });
  const settings = useStore(form.store, (state) => state.values.settings);
  return (
    <CreatePage
      title={t("chatRules.create")}
      {...state}
      form={form}
      submitLabel={t("chatRules.create")}
      onCancel={() => void navigate(CHAT_RULE_LIST)}
      aside={<TryRuleCard settings={settings} />}
    >
      <ChatRuleFields form={form} fields="settings" />
    </CreatePage>
  );
}
