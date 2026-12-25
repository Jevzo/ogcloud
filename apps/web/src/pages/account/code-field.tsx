import { Input } from "@ogcloud/ui";
import type { TFunction } from "i18next";
import { CheckedField } from "../../check.tsx";

const CODE_LENGTH = 6;

/** A six-digit code from an authenticator app; its problem is the form's `code`. */
export function CodeField({
  label,
  value,
  onChange,
}: {
  label: string;
  value: string;
  onChange: (code: string) => void;
}) {
  return (
    <CheckedField name="code" label={label}>
      {(control) => (
        <Input
          {...control}
          mono
          inputMode="numeric"
          autoComplete="one-time-code"
          maxLength={CODE_LENGTH}
          value={value}
          onChange={(event) => onChange(event.target.value.replace(/\D/g, ""))}
        />
      )}
    </CheckedField>
  );
}

/** What is wrong with a code before anybody checks it. */
export function codeProblem(
  code: string,
  t: TFunction<"web">,
): string | undefined {
  return code.length === CODE_LENGTH ? undefined : t("forms.code");
}
