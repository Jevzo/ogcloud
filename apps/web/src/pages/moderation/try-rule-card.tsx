import type { ChatRuleSettings, TryChatRuleView } from "@ogcloud/api-client";
import { useChatRuleAttemptHook } from "@ogcloud/api-client/react";
import { Card, Field, Input, Note } from "@ogcloud/ui";
import { keepPreviousData, useQuery } from "@tanstack/react-query";
import type { TFunction } from "i18next";
import { CircleCheck, MessageSquareOff, TriangleAlert } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { TYPING_PAUSE_MS, useDebounced } from "../../debounce.ts";
import { messageOf } from "../../errors.ts";
import type { ChatRuleKind } from "./chat-rule-look.tsx";

// As long as Minecraft lets somebody write at once.
const LONGEST_MESSAGE = 256;
const TRY_KEY = "chat-rule-try";

/** What a message comes to, in words. */
function verdict(
  kind: ChatRuleKind,
  { held, part }: TryChatRuleView,
  t: TFunction<"web">,
): string {
  if (kind === "REPEATS")
    return t(held ? "chatRules.try.repeat" : "chatRules.try.short");
  if (!held) return t("chatRules.try.passes");
  return part == null
    ? t("chatRules.try.held")
    : t("chatRules.try.heldFor", { part });
}

/** Beside a rule: whether a message would get past it as it stands in the form, judged by the API (D-0366). */
export function TryRuleCard({ settings }: { settings: ChatRuleSettings }) {
  const { t } = useTranslation("web");
  const attempt = useChatRuleAttemptHook();
  const [text, setText] = useState("");
  // Neither its name nor what it costs changes what it holds back.
  const typed = { settings: { ...settings, punishment: null }, text };
  const asked = useDebounced(JSON.stringify(typed), TYPING_PAUSE_MS);
  const answer = useQuery({
    queryKey: [TRY_KEY, asked],
    queryFn: async () => ({
      kind: settings.kind,
      found: (await attempt(JSON.parse(asked) as typeof typed)).data,
    }),
    enabled: text.trim() !== "",
    placeholderData: keepPreviousData,
  });
  return (
    <Card title={t("chatRules.try.title")}>
      <div className="flex flex-col gap-3">
        <Field
          label={t("chatRules.try.message")}
          hint={t("chatRules.try.hint")}
        >
          {(control) => (
            <Input
              {...control}
              maxLength={LONGEST_MESSAGE}
              value={text}
              onChange={(event) => setText(event.target.value)}
            />
          )}
        </Field>
        {text.trim() === "" ? null : answer.error !== null ? (
          <Note tone="danger" icon={TriangleAlert}>
            {messageOf(answer.error, t)}
          </Note>
        ) : answer.data === undefined ? null : (
          <Note
            tone={answer.data.found.held ? "warning" : "success"}
            icon={answer.data.found.held ? MessageSquareOff : CircleCheck}
          >
            {verdict(answer.data.kind, answer.data.found, t)}
          </Note>
        )}
      </div>
    </Card>
  );
}
