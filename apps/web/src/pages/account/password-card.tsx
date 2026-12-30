import { useMeChangePassword } from "@ogcloud/api-client/react";
import {
  Button,
  Card,
  CheckedField,
  CheckedForm,
  Input,
  Note,
  useCheck,
} from "@ogcloud/ui";
import { LogOut } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { useSignOut } from "../../session-context.ts";
import { passwordProblem } from "../users/new-password-field.tsx";

/** Changes the user's own password; that ends every login, this one too, so the dashboard signs in again. */
export function PasswordCard() {
  const { t } = useTranslation("web");
  const signOut = useSignOut();
  const [current, setCurrent] = useState("");
  const [next, setNext] = useState("");
  const [repeated, setRepeated] = useState("");
  const change = useMeChangePassword();
  const send = useSend(change.mutateAsync, {
    done: t("account.password.changed"),
    onDone: () => void signOut(),
  });
  const mismatch =
    repeated === next ? undefined : t("account.password.mismatch");

  const check = useCheck(
    {
      current: current === "" ? t("forms.required") : undefined,
      next: passwordProblem(next, t),
      repeated: mismatch,
    },
    () => void send({ data: { currentPassword: current, newPassword: next } }),
  );

  return (
    <Card title={t("account.password.title")}>
      <CheckedForm check={check} className="flex flex-col gap-3">
        <CheckedField name="current" label={t("account.password.current")}>
          {(control) => (
            <Input
              {...control}
              type="password"
              autoComplete="current-password"
              value={current}
              onChange={(event) => setCurrent(event.target.value)}
            />
          )}
        </CheckedField>
        <div className="grid grid-cols-2 gap-4">
          <CheckedField
            name="next"
            label={t("account.password.new")}
            hint={t("users.password.hint")}
          >
            {(control) => (
              <Input
                {...control}
                type="password"
                autoComplete="new-password"
                value={next}
                onChange={(event) => setNext(event.target.value)}
              />
            )}
          </CheckedField>
          <CheckedField
            name="repeated"
            label={t("account.password.repeat")}
            error={repeated === "" ? undefined : mismatch}
          >
            {(control) => (
              <Input
                {...control}
                type="password"
                autoComplete="new-password"
                value={repeated}
                onChange={(event) => setRepeated(event.target.value)}
              />
            )}
          </CheckedField>
        </div>
        <Note tone="info" icon={LogOut}>
          {t("account.password.signsOut")}
        </Note>
        <div className="flex justify-end">
          <Button type="submit" kind="primary" loading={change.isPending}>
            {t("account.password.submit")}
          </Button>
        </div>
      </CheckedForm>
    </Card>
  );
}
