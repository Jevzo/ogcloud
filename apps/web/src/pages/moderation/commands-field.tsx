import { moderationSettingUpdateBodySettingsMutedCommandsItemRegExp as COMMAND } from "@ogcloud/api-client/zod";
import { useTranslation } from "react-i18next";
import { ListField } from "../../entry-list.tsx";

/** The commands in a text, however they are parted: "/msg, /r whisper". */
const commandsIn = (text: string): string[] =>
  text
    .split(/[\s,]+/)
    .map((command) => command.replace(/^\/+/, "").toLowerCase())
    .filter((command) => command !== "");

/** The first of [commands] that no server could have. */
export function invalidCommand(
  commands: readonly string[],
): string | undefined {
  return commands.find((command) => !COMMAND.test(command));
}

/** The commands muted players cannot use, with or without their slash. */
export function CommandsField() {
  const { t } = useTranslation("web");
  return (
    <ListField
      label={t("moderation.texts.command")}
      hint={t("moderation.texts.commandsHint")}
      none={t("moderation.texts.noCommands")}
      placeholder={t("moderation.texts.commandsPlaceholder")}
      mono
      read={commandsIn}
      shown={(command) => `/${command}`}
    />
  );
}
