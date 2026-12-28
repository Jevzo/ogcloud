import { Field, Textarea } from "@ogcloud/ui";
import { useState } from "react";
import { useFieldContext, useFieldError } from "../../form.tsx";

const same = (a: readonly string[], b: readonly string[]) =>
  a.length === b.length && a.every((entry, index) => entry === b[index]);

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
