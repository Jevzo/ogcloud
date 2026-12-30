import { Button, CheckedField, Input } from "@ogcloud/ui";
import type { TFunction } from "i18next";
import { Dices } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";

// Letters and digits without look-alikes (0/O, 1/l/I), so a generated password can be read out or typed.
const ALPHABET = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKMNPQRSTUVWXYZ23456789";
const GENERATED_LENGTH = 20;
// The API wants 12 characters and takes 72 bytes, bcrypt's limit (D-0094).
const MIN_CHARACTERS = 12;
const MAX_BYTES = 72;

/** A random password from the browser's CSPRNG, without modulo bias. */
function generatePassword(): string {
  const limit = 256 - (256 % ALPHABET.length);
  let password = "";
  while (password.length < GENERATED_LENGTH) {
    for (const byte of crypto.getRandomValues(
      new Uint8Array(GENERATED_LENGTH),
    )) {
      if (byte < limit && password.length < GENERATED_LENGTH) {
        password += ALPHABET[byte % ALPHABET.length];
      }
    }
  }
  return password;
}

/** Why the API would refuse a new password, or none when it fits. */
export function passwordProblem(
  password: string,
  t: TFunction<"web">,
): string | undefined {
  if (password === "") return t("forms.required");
  if ([...password].length < MIN_CHARACTERS) {
    return t("users.password.tooShort");
  }
  const bytes = new TextEncoder().encode(password).length;
  return bytes > MAX_BYTES ? t("users.password.tooLong") : undefined;
}

/**
 * A password an admin sets for someone else: typed, or generated and shown so it can be passed on. Its problem is the
 * form's `password`.
 */
export function NewPasswordField({
  value,
  onChange,
}: {
  value: string;
  onChange: (password: string) => void;
}) {
  const { t } = useTranslation("web");
  const [shown, setShown] = useState(false);
  return (
    <CheckedField
      name="password"
      label={t("users.password.label")}
      hint={t("users.password.hint")}
    >
      {(control) => (
        <div className="flex gap-2">
          <Input
            {...control}
            className="flex-1"
            mono={shown}
            type={shown ? "text" : "password"}
            autoComplete="new-password"
            value={value}
            onChange={(event) => onChange(event.target.value)}
          />
          <Button
            icon={Dices}
            onClick={() => {
              onChange(generatePassword());
              setShown(true);
            }}
          >
            {t("users.password.generate")}
          </Button>
        </div>
      )}
    </CheckedField>
  );
}

function PasswordInput({
  name,
  label,
  hint,
  error,
  autoComplete,
  value,
  onChange,
}: {
  /** Its name in its form's problems. */
  name: string;
  label: string;
  hint?: string;
  error?: string | undefined;
  autoComplete: "current-password" | "new-password";
  value: string;
  onChange: (value: string) => void;
}) {
  return (
    <CheckedField name={name} label={label} hint={hint} error={error}>
      {(control) => (
        <Input
          {...control}
          type="password"
          autoComplete={autoComplete}
          value={value}
          onChange={(event) => onChange(event.target.value)}
        />
      )}
    </CheckedField>
  );
}

/** The caller's current password, which changes to their sign-in need (D-0217, D-0224); its problem is `current`. */
export function CurrentPasswordField({
  value,
  onChange,
}: {
  value: string;
  onChange: (password: string) => void;
}) {
  const { t } = useTranslation("web");
  return (
    <PasswordInput
      name="current"
      label={t("account.password.current")}
      autoComplete="current-password"
      value={value}
      onChange={onChange}
    />
  );
}

/** A password somebody chooses for themselves, typed twice. */
export interface ChosenPassword {
  password: string;
  repeated: string;
}

export const NO_PASSWORD: ChosenPassword = { password: "", repeated: "" };

/** What is wrong with a chosen password, by the names of its two fields. */
export function chosenPasswordProblems(
  { password, repeated }: ChosenPassword,
  t: TFunction<"web">,
) {
  return {
    password: passwordProblem(password, t),
    repeated:
      repeated === ""
        ? t("account.password.repeatIt")
        : repeated === password
          ? undefined
          : t("account.password.mismatch"),
  };
}

/** The two fields of a chosen password, side by side. */
export function ChosenPasswordFields({
  value,
  onChange,
}: {
  value: ChosenPassword;
  onChange: (value: ChosenPassword) => void;
}) {
  const { t } = useTranslation("web");
  return (
    <div className="grid grid-cols-2 gap-4">
      <PasswordInput
        name="password"
        label={t("account.password.new")}
        hint={t("users.password.hint")}
        autoComplete="new-password"
        value={value.password}
        onChange={(password) => onChange({ ...value, password })}
      />
      <PasswordInput
        name="repeated"
        label={t("account.password.repeat")}
        // Said as soon as something else was typed, not only when the form is sent.
        error={
          value.repeated === ""
            ? undefined
            : chosenPasswordProblems(value, t).repeated
        }
        autoComplete="new-password"
        value={value.repeated}
        onChange={(repeated) => onChange({ ...value, repeated })}
      />
    </div>
  );
}
