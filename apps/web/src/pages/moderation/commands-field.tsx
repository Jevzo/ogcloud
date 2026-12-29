import { moderationSettingUpdateBodySettingsMutedCommandsItemRegExp as COMMAND } from "@ogcloud/api-client/zod";
import { useTranslation } from "react-i18next";
import { ListField } from "./list-field.tsx";

/** The commands in a text, however they are parted: "/msg, /r whisper". */
const commandsIn = (text: string): string[] => [
  ...new Set(
    text
      .split(/[\s,]+/)
      .map((command) => command.replace(/^\/+/, "").toLowerCase())
      .filter((command) => command !== ""),
  ),
];

/** The first of [commands] that no server could have. */
export function invalidCommand(
  commands: readonly string[],
): string | undefined {
  return commands.find((command) => !COMMAND.test(command));
}

/** The commands muted players cannot use, one after the other; slashes and commas are taken and left out. */
export function CommandsField() {
  const { t } = useTranslation("web");
  return (
    <ListField
      label={t("moderation.texts.commands")}
      hint={t("moderation.texts.commandsHint")}
      placeholder={t("moderation.texts.commandsPlaceholder")}
      mono
      read={commandsIn}
      write={(commands) => commands.map((command) => `/${command}`).join(" ")}
    />
  );
}
