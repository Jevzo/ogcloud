import { DesktopLogin } from "@ogcloud/auth";
import { BrandedPage, Button, Note } from "@ogcloud/ui";
import {
  CloudOff,
  LogIn,
  type LucideIcon,
  RotateCw,
  TriangleAlert,
} from "lucide-react";
import { type ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";
import { causeOf, refusalOf, technicalOf, useFailureToast } from "../errors.ts";
import { useSession, useSignIn } from "../session-context.ts";

/** Nobody is signed in: the browser leaves for the sign-in page by itself, the desktop app waits for a click. */
export function SignedOut() {
  return useSession() instanceof DesktopLogin ? (
    <DesktopSignIn />
  ) : (
    <LeavingToSignIn />
  );
}

/** The desktop app signs in through the system's browser; whatever offers that goes away once it is done. */
function useDesktopSignIn() {
  const { t } = useTranslation("web");
  const signIn = useSignIn();
  const [waiting, setWaiting] = useState(false);
  const [failure, setFailure] = useState<string>();
  const begin = () => {
    setWaiting(true);
    setFailure(undefined);
    signIn().catch((error: unknown) => {
      console.warn("Signing in through the browser failed", error);
      setWaiting(false);
      setFailure(refusalOf(error, t));
    });
  };
  const step: "waiting" | "start" = waiting ? "waiting" : "start";
  return { step, failure, begin };
}

/** The desktop app's login ended under an open page. What was typed there stays, so this asks and does not leave. */
export function LoginEnded() {
  const { t } = useTranslation("web");
  const { step, failure, begin } = useDesktopSignIn();
  return (
    <div
      data-pinned=""
      className="sticky top-header z-20 px-6 pt-3"
      aria-live="polite"
    >
      <Note
        tone={failure === undefined ? "warning" : "danger"}
        icon={TriangleAlert}
        action={
          <Button size="sm" icon={LogIn} onClick={begin}>
            {t(`signIn.desktop.${step}.action`)}
          </Button>
        }
      >
        {failure ??
          t(
            step === "waiting"
              ? "signIn.desktop.waiting.text"
              : "signIn.desktop.ended",
          )}
      </Note>
    </div>
  );
}

function DesktopSignIn() {
  const { t } = useTranslation("web");
  const { step, failure, begin } = useDesktopSignIn();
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
          kind={step === "waiting" ? "secondary" : "primary"}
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
  const signIn = useSignIn();
  const failed = useFailureToast();
  return (
    <BrandedPage>
      <div className="flex items-center justify-between gap-3">
        <h1 className="text-heading">{t("signIn.redirecting")}</h1>
        {session === null ? null : (
          <Button icon={LogIn} onClick={() => signIn().catch(failed)}>
            {t("signIn.action")}
          </Button>
        )}
      </div>
    </BrandedPage>
  );
}

/** Why there is no dashboard to see, on a page that stands alone, with what to do about it. */
export function FailurePage({
  icon: Icon,
  title,
  text,
  technical,
  actions,
}: {
  icon: LucideIcon;
  title: string;
  text: string;
  /** The failure as it was thrown, for whoever looks into it. */
  technical?: string;
  actions: ReactNode;
}) {
  return (
    <BrandedPage>
      <div className="flex flex-col gap-3">
        <Icon
          aria-hidden="true"
          size={22}
          strokeWidth={1.5}
          className="text-text-2"
        />
        <h1 className="text-title">{title}</h1>
        <p className="text-text-2">{text}</p>
        {technical === undefined ? null : (
          <p className="font-mono text-meta text-text-3">{technical}</p>
        )}
        <div className="flex justify-end gap-2 pt-2">{actions}</div>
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
  const signIn = useSignIn();
  const failed = useFailureToast();
  const cause = causeOf(error);
  return (
    <FailurePage
      icon={CloudOff}
      title={t("shell.failure.title")}
      text={t(
        cause === undefined ? "shell.failure.other" : `errors.cause.${cause}`,
      )}
      technical={technicalOf(error)}
      actions={
        <>
          {session === null ? null : (
            <Button icon={LogIn} onClick={() => signIn().catch(failed)}>
              {t("shell.failure.signIn")}
            </Button>
          )}
          <Button kind="primary" icon={RotateCw} onClick={onRetry}>
            {t("actions.retry")}
          </Button>
        </>
      }
    />
  );
}
