import { Field, Textarea } from "@ogcloud/ui";
import type { TFunction } from "i18next";
import { useState } from "react";
import { useFieldContext, useFieldError } from "../../form.tsx";

const same = (a: readonly string[], b: readonly string[]) =>
  a.length === b.length && a.every((entry, index) => entry === b[index]);

/** One a line; the same one twice counts once, whatever its case. */
export function linesIn(text: string): string[] {
  const lines = new Map<string, string>();
  for (const line of text.split("\n")) {
    const entry = line.trim().replaceAll(/\s+/g, " ");
    const key = entry.toLowerCase();
    if (entry !== "" && !lines.has(key)) lines.set(key, entry);
  }
  return [...lines.values()];
}

export const asLines = (entries: readonly string[]) => entries.join("\n");

const SHOWN_LETTERS = 20;

/** Why the API would refuse this many entries, or entries this long. */
export function listProblem(
  entries: readonly string[],
  { longest, most }: { longest: number; most: number },
  t: TFunction<"web">,
): string | undefined {
  const long = entries.find((entry) => entry.length > longest);
  if (long !== undefined)
    return t("forms.entryLong", {
      entry: `${long.slice(0, SHOWN_LETTERS)}…`,
      limit: longest,
    });
  return entries.length > most
    ? t("forms.entriesMany", { limit: most })
    : undefined;
}

interface ListFieldProps {
  label: string;
  hint: string;
  placeholder?: string;
  mono?: boolean;
  /** The entries in a text, however they are parted in it. */
  read: (text: string) => string[];
  write: (entries: readonly string[]) => string;
}

/** A form's list of entries, written as one text. */
export function ListField({
  label,
  hint,
  read,
  write,
  ...area
}: ListFieldProps) {
  const field = useFieldContext<string[]>();
  const error = useFieldError();
  const [typed, setTyped] = useState<string | null>(null);
  const value = field.state.value;
  // Whatever else sets the value, such as Discard, also replaces what was typed.
  const text =
    typed !== null && same(read(typed), value) ? typed : write(value);
  return (
    <Field label={label} hint={hint} error={error}>
      {(control) => (
        <Textarea
          {...control}
          {...area}
          spellCheck={false}
          value={text}
          onBlur={() => {
            setTyped(null);
            field.handleBlur();
          }}
          onChange={(event) => {
            setTyped(event.target.value);
            field.handleChange(read(event.target.value));
          }}
        />
      )}
    </Field>
  );
}
