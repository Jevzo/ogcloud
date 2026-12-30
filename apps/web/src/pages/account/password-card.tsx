import { useMeChangePassword } from "@ogcloud/api-client/react";
import { Button, Card, CheckedForm, Note, useCheck } from "@ogcloud/ui";
import { LogOut } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import {
  ChosenPasswordFields,
  CurrentPasswordField,
  chosenPasswordProblems,
  NO_PASSWORD,
} from "../../passwords.tsx";
import { useSignOut } from "../../session-context.ts";

/** Changes the user's own password; that ends every login, this one too, so the dashboard signs in again. */
export function PasswordCard() {
  const { t } = useTranslation("web");
  const signOut = useSignOut();
  const [current, setCurrent] = useState("");
  const [next, setNext] = useState(NO_PASSWORD);
  const change = useMeChangePassword();
  const send = useSend(change.mutateAsync, {
    done: t("account.password.changed"),
    onDone: () => void signOut(),
  });
  const check = useCheck(
    {
      current: current === "" ? t("forms.required") : undefined,
      ...chosenPasswordProblems(next, t),
    },
    () =>
      void send({
        data: { currentPassword: current, newPassword: next.password },
      }),
  );

  return (
    <Card title={t("account.password.title")}>
      <CheckedForm check={check} className="flex flex-col gap-3">
        <CurrentPasswordField value={current} onChange={setCurrent} />
        <ChosenPasswordFields value={next} onChange={setNext} />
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
