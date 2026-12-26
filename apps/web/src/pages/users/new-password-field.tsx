import { Button, Input } from "@ogcloud/ui";
import type { TFunction } from "i18next";
import { Dices } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { CheckedField } from "../../check.tsx";

// Letters and digits without look-alikes (0/O, 1/l/I), so a generated password can be read out or typed.
const ALPHABET = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKMNPQRSTUVWXYZ23456789";
const GENERATED_LENGTH = 20;
// The API wants 12 characters and takes 72 bytes, bcrypt's limit (D-0094).
const MIN_CHARACTERS = 12;
const MAX_BYTES = 72;

/** A random password from the browser's CSPRNG, without modulo bias. */
export function generatePassword(): string {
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
