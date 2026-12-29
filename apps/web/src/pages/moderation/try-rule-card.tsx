import type { ChatRuleSettings, TryChatRuleView } from "@ogcloud/api-client";
import { useChatRuleAttemptHook } from "@ogcloud/api-client/react";
import { ChatRuleAttemptBody } from "@ogcloud/api-client/zod";
import { Card, cn, Field, Input, Note } from "@ogcloud/ui";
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

interface Attempt {
  settings: ChatRuleSettings;
  text: string;
}

/** What a rule needs hangs on its kind, which the contract cannot say. An empty number is null once it is sent. */
const FILLED: Record<ChatRuleKind, (settings: ChatRuleSettings) => boolean> = {
  WORDS: ({ words }) => words.length > 0,
  LINKS: () => true,
  REPEATS: ({ repeatSeconds }) => repeatSeconds !== null,
  CAPITALS: ({ capitalPercent, capitalLetters }) =>
    capitalPercent !== null && capitalLetters !== null,
};

/** A half-filled form is not asked about: its fields say what is missing. */
const canBeAsked = (attempt: Attempt) =>
  attempt.text.trim() !== "" &&
  FILLED[attempt.settings.kind](attempt.settings) &&
  ChatRuleAttemptBody.safeParse(attempt).success;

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
  // Neither its name, nor whether it is in use, nor what it costs changes what it holds back.
  const typed = JSON.stringify({
    settings: { ...settings, name: "-", enabled: true, punishment: null },
    text,
  } satisfies Attempt);
  const settled = useDebounced(typed, TYPING_PAUSE_MS);
  const asked: Attempt = JSON.parse(settled);
  const answer = useQuery({
    queryKey: [TRY_KEY, settled],
    queryFn: async () => ({
      kind: asked.settings.kind,
      found: (await attempt(asked)).data,
    }),
    enabled: canBeAsked(asked),
    placeholderData: keepPreviousData,
  });
  // The last verdict stays, dimmed, until the next one, but never for another kind or for nothing.
  const shown = text.trim() !== "" && canBeAsked(asked);
  const behind = settled !== typed || answer.isPlaceholderData;
  const judged = answer.data?.kind === settings.kind ? answer.data : undefined;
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
        <div
          aria-live="polite"
          aria-busy={behind}
          className={cn("transition-opacity", behind && "opacity-60")}
        >
          {!shown ? null : answer.error !== null ? (
            <Note tone="danger" icon={TriangleAlert}>
              {messageOf(answer.error, t)}
            </Note>
          ) : judged === undefined ? null : (
            <Note
              tone={judged.found.held ? "warning" : "success"}
              icon={judged.found.held ? MessageSquareOff : CircleCheck}
            >
              {verdict(judged.kind, judged.found, t)}
            </Note>
          )}
        </div>
      </div>
    </Card>
  );
}
