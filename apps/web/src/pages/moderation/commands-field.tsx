import { moderationSettingUpdateBodySettingsMutedCommandsItemRegExp as COMMAND } from "@ogcloud/api-client/zod";
import { Field, Textarea } from "@ogcloud/ui";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useFieldContext, useFieldError } from "../../form.tsx";

/** The commands in a text, however they are parted: "/msg, /r whisper". */
const commandsIn = (text: string): string[] => [
  ...new Set(
    text
      .split(/[\s,]+/)
      .map((command) => command.replace(/^\/+/, "").toLowerCase())
      .filter((command) => command !== ""),
  ),
];

const same = (a: readonly string[], b: readonly string[]) =>
  a.length === b.length && a.every((command, index) => command === b[index]);

/** The first of [commands] that no server could have. */
export function invalidCommand(
  commands: readonly string[],
): string | undefined {
  return commands.find((command) => !COMMAND.test(command));
}

/** A list of commands written one after the other; slashes and commas are taken and left out. */
export function CommandsField({
  label,
  hint,
}: {
  label: string;
  hint: string;
}) {
  const { t } = useTranslation("web");
  const field = useFieldContext<string[]>();
  const error = useFieldError();
  const [typed, setTyped] = useState<string | null>(null);
  const value = field.state.value;
  // Whatever else sets the value, such as Discard, also replaces what was typed.
  const text =
    typed !== null && same(commandsIn(typed), value)
      ? typed
      : value.map((command) => `/${command}`).join(" ");
  return (
    <Field label={label} hint={hint} error={error}>
      {(control) => (
        <Textarea
          {...control}
          mono
          spellCheck={false}
          placeholder={t("moderation.texts.commandsPlaceholder")}
          value={text}
          onBlur={() => {
            setTyped(null);
            field.handleBlur();
          }}
          onChange={(event) => {
            setTyped(event.target.value);
            field.handleChange(commandsIn(event.target.value));
          }}
        />
      )}
    </Field>
  );
}
