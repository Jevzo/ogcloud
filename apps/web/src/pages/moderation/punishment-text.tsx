import type { TextPreviewRequestField } from "@ogcloud/api-client";
import {
  ChatPreview,
  DisconnectPreview,
  type GameSpan,
  PreviewFrame,
} from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import type { Client } from "../../client-switch.tsx";
import { type PlaceholderValues, useTextPreview } from "../../texts.ts";
import type { PunishmentKind } from "./punishment-look.tsx";

/** What each kind's text is to the API, which decides its placeholders (D-0364). */
export const TEXT_FIELD = {
  MUTE: "MUTE_MESSAGE",
  KICK: "PUNISHMENT_KICK_MESSAGE",
  BAN: "BAN_MESSAGE",
} as const satisfies Record<PunishmentKind, TextPreviewRequestField>;

/** The settings' field with a kind's text, which templates without one of their own show. */
export const NETWORK_TEXT = {
  MUTE: "muteMessage",
  KICK: "kickMessage",
  BAN: "banMessage",
} as const;

const NOTHING: readonly GameSpan[] = [];

/** What a punished player reads, where the game shows it: the chat while muted, its own screen without a connection. */
export function PunishmentText({
  kind,
  text,
  values,
  client,
}: {
  kind: PunishmentKind;
  text: string;
  /** In place of the API's samples, such as a template's own reason. */
  values?: PlaceholderValues;
  client: Client;
}) {
  const { t } = useTranslation("web");
  const preview = useTextPreview(TEXT_FIELD[kind], text, values);
  const spans = preview.data?.rendering?.[client] ?? NOTHING;
  return (
    <PreviewFrame label={t(`moderation.shown.${kind}`)}>
      {kind === "MUTE" ? (
        <ChatPreview lines={[spans]} />
      ) : (
        <DisconnectPreview spans={spans} />
      )}
    </PreviewFrame>
  );
}
