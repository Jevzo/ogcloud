import type { TextPreviewRequestField } from "@ogcloud/api-client";
import { ChatPreview, DisconnectPreview, PreviewFrame } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { loadFailure } from "../../errors.ts";
import { LoadFailed } from "../../load-failed.tsx";
import {
  type Client,
  type PlaceholderValues,
  spansOf,
  useTextPreview,
} from "../../texts.ts";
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
  const spans = spansOf(preview, client);
  const failure = loadFailure(preview, t);
  return (
    <PreviewFrame label={t(`moderation.shown.${kind}`)}>
      {failure !== undefined ? (
        <LoadFailed failure={failure} />
      ) : kind === "MUTE" ? (
        <ChatPreview lines={[spans]} />
      ) : (
        <DisconnectPreview spans={spans} />
      )}
    </PreviewFrame>
  );
}
