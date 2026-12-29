import type { ChatRuleSettings } from "@ogcloud/api-client";
import {
  getChatRuleListQueryKey,
  useChatRuleCreate,
} from "@ogcloud/api-client/react";
import { ChatRuleCreateBody } from "@ogcloud/api-client/zod";
import { useToast } from "@ogcloud/ui";
import { useStore } from "@tanstack/react-form";
import { useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { CreatePage } from "../../editing.tsx";
import { useFailureToast } from "../../errors.ts";
import { contractSchema, countChanges, useAppForm } from "../../form.tsx";
import { invalidatePaths } from "../../queries.ts";
import { ChatRuleFields, NEW_CHAT_RULE } from "./chat-rule-fields.tsx";
import { TryRuleCard } from "./try-rule-card.tsx";

const CreateForm = contractSchema<{ settings: ChatRuleSettings }>(
  ChatRuleCreateBody,
);
const LIST = { to: "/moderation", search: { section: "rules" } } as const;

/** One more thing nobody may write. */
export function ChatRuleCreatePage() {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
  const navigate = useNavigate();
  const client = useQueryClient();
  const create = useChatRuleCreate({
    mutation: {
      onSettled: () => invalidatePaths(client, [getChatRuleListQueryKey()[0]]),
    },
  });
  const form = useAppForm({
    defaultValues: { settings: NEW_CHAT_RULE },
    validators: { onChange: CreateForm },
    canSubmitWhenInvalid: true,
    onSubmit: ({ value }) =>
      create.mutateAsync({ data: value }).then(() => {
        toast({ message: t("chatRules.created") });
        void navigate({ ...LIST, ignoreBlocker: true });
      }, failed),
  });
  const submitting = useStore(form.store, (state) => state.isSubmitting);
  const settings = useStore(form.store, (state) => state.values.settings);
  return (
    <CreatePage
      title={t("chatRules.create")}
      form={form}
      filled={() => countChanges(NEW_CHAT_RULE, form.state.values.settings) > 0}
      submitting={submitting}
      submitLabel={t("chatRules.create")}
      onCancel={() => void navigate(LIST)}
      aside={<TryRuleCard settings={settings} />}
    >
      <ChatRuleFields form={form} fields="settings" />
    </CreatePage>
  );
}
