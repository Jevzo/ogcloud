import { useMeChangePassword } from "@ogcloud/api-client/react";
import { Button, Card, Input, Note, useToast } from "@ogcloud/ui";
import { LogOut } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { CheckedField, CheckedForm, useCheck } from "../../check.tsx";
import { useFailureToast } from "../../errors.ts";
import { useSignOut } from "../../session-context.ts";
import { passwordProblem } from "../users/new-password-field.tsx";

/** Changes the user's own password; that ends every login, this one too, so the dashboard signs in again. */
export function PasswordCard() {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
  const signOut = useSignOut();
  const [current, setCurrent] = useState("");
  const [next, setNext] = useState("");
  const [repeated, setRepeated] = useState("");
  const change = useMeChangePassword();
  const mismatch =
    repeated === next ? undefined : t("account.password.mismatch");

  const submit = () =>
    change.mutate(
      { data: { currentPassword: current, newPassword: next } },
      {
        onSuccess: () => {
          toast({ message: t("account.password.changed") });
          void signOut();
        },
        onError: failed,
      },
    );
  const check = useCheck(
    {
      current: current === "" ? t("forms.required") : undefined,
      next: passwordProblem(next, t),
      repeated: mismatch,
    },
    submit,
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
