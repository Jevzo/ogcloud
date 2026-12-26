import { DesktopLogin } from "@ogcloud/auth";
import { Button, Note } from "@ogcloud/ui";
import { CloudOff, LogIn, RotateCw, TriangleAlert } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { signIn } from "../auth.ts";
import { BrandedPage } from "../branded-page.tsx";
import { causeOf, refusalOf, technicalOf, useFailureToast } from "../errors.ts";
import { useSession } from "../session-context.ts";

/** Nobody is signed in: the browser leaves for the sign-in page by itself, the desktop app waits for a click. */
export function SignedOut() {
  const session = useSession();
  return session instanceof DesktopLogin ? (
    <DesktopSignIn login={session} />
  ) : (
    <LeavingToSignIn />
  );
}

/** The desktop app signs in through the system's browser, and this page goes on once that is done. */
function DesktopSignIn({ login }: { login: DesktopLogin }) {
  const { t } = useTranslation("web");
  const [waiting, setWaiting] = useState(false);
  const [failure, setFailure] = useState<string>();
  const begin = () => {
    setWaiting(true);
    setFailure(undefined);
    signIn(login).catch((error: unknown) => {
      console.warn("Signing in through the browser failed", error);
      setWaiting(false);
      setFailure(refusalOf(error, t));
    });
  };
  const step = waiting ? "waiting" : "start";
  return (
    <BrandedPage>
      <div className="flex flex-col gap-3" aria-live="polite">
        <h1 className="text-title">{t(`signIn.desktop.${step}.title`)}</h1>
        <p className="text-text-2">{t(`signIn.desktop.${step}.text`)}</p>
        {failure === undefined ? null : (
          <Note tone="danger" icon={TriangleAlert}>
            {failure}
          </Note>
        )}
        <Button
          kind={waiting ? "secondary" : "primary"}
          icon={LogIn}
          onClick={begin}
          className="mt-2 self-end"
        >
          {t(`signIn.desktop.${step}.action`)}
        </Button>
      </div>
    </BrandedPage>
  );
}

/** While the browser leaves for the sign-in page; the button is for whoever comes back from there. */
function LeavingToSignIn() {
  const { t } = useTranslation("web");
  const session = useSession();
  const failed = useFailureToast();
  return (
    <BrandedPage>
      <div className="flex items-center justify-between gap-3">
        <h1 className="text-heading">{t("signIn.redirecting")}</h1>
        {session === null ? null : (
          <Button icon={LogIn} onClick={() => signIn(session).catch(failed)}>
            {t("signIn.action")}
          </Button>
        )}
      </div>
    </BrandedPage>
  );
}

/** When the signed-in user's profile cannot load, the shell cannot draw: this says why in plain words, with a way on. */
export function ShellFailure({
  error,
  onRetry,
}: {
  error: unknown;
  onRetry: () => void;
}) {
  const { t } = useTranslation("web");
  const session = useSession();
  const failed = useFailureToast();
  const cause = causeOf(error);
  return (
    <BrandedPage>
      <div className="flex flex-col gap-3">
        <CloudOff
          aria-hidden="true"
          size={22}
          strokeWidth={1.5}
          className="text-text-2"
        />
        <h1 className="text-title">{t("shell.failure.title")}</h1>
        <p className="text-text-2">
          {t(
            cause === undefined
              ? "shell.failure.other"
              : `errors.cause.${cause}`,
          )}
        </p>
        <p className="font-mono text-meta text-text-3">{technicalOf(error)}</p>
        <div className="flex justify-end gap-2 pt-2">
          {session === null ? null : (
            <Button icon={LogIn} onClick={() => signIn(session).catch(failed)}>
              {t("shell.failure.signIn")}
            </Button>
          )}
          <Button kind="primary" icon={RotateCw} onClick={onRetry}>
            {t("errors.retry")}
          </Button>
        </div>
      </div>
    </BrandedPage>
  );
}
