import type { LoginCsrf, LoginState, TotpSetup } from "@ogcloud/api-client";
import { meRenamePasskeyBodyLabelMax } from "@ogcloud/api-client/zod";
import {
  BrandedPage,
  Button,
  CheckedField,
  CheckedForm,
  CopyField,
  Field,
  Input,
  Note,
  useCheck,
} from "@ogcloud/ui";
import {
  ArrowLeft,
  Fingerprint,
  KeyRound,
  Smartphone,
  TriangleAlert,
} from "lucide-react";
import {
  createContext,
  type ReactNode,
  useCallback,
  useContext,
  useEffect,
  useId,
  useState,
} from "react";
import { useTranslation } from "react-i18next";
import { HttpStatus, statusOf } from "../http.ts";
import { QrCode } from "../qr-code.tsx";
import {
  type PasskeyProblem,
  passkeyProblemOf,
  registerPasskey,
  signInWithPasskey,
} from "./webauthn.ts";

/** Where the state and the authenticator secret come from: the API, or fixtures in mocks mode. */
export interface LoginSource {
  state: () => Promise<LoginState>;
  totpSetup: () => Promise<TotpSetup>;
  /** Ends the login session a password began, so somebody else can sign in. */
  leave: () => Promise<void>;
}

const LOGIN = "/login";
const CONTINUE = "/login/mfa/continue";
// The account page sends users here to add a passkey, and gets them back (D-0218).
const ADD_PASSKEY = "/login/passkeys/new";
const ACCOUNT = "/account?section=security";

/**
 * Why the API sent a step back: what was entered is wrong, the account (D-0293) or this connection has to wait, or the
 * page outlived its login session (D-0220).
 */
const REFUSALS = ["error", "wait", "limited", "expired"] as const;
type Refusal = (typeof REFUSALS)[number];

function refusalOf(query: URLSearchParams): Refusal | null {
  const reason = query.get("error");
  if (reason === null) return null;
  return REFUSALS.find((refusal) => refusal === reason) ?? "error";
}

type SetupRefusal = Extract<Refusal, "error" | "limited">;

/** Why the code that ends an authenticator's setup came back; the other reasons belong to signing in. */
function ofSetup(refusal: Refusal | null): SetupRefusal | null {
  return refusal === "error" || refusal === "limited" ? refusal : null;
}

/** Reads the login state again, with a fresh form token, after a passkey step was refused for its old one. */
const RenewContext = createContext<() => void>(() => undefined);

/** The branded sign-in (D-0212): plain form posts to Spring's endpoints, and WebAuthn for passkeys. */
export function LoginApp({ source }: { source: LoginSource }) {
  const { t } = useTranslation("login");
  const [state, setState] = useState<LoginState | null>(null);
  const [failed, setFailed] = useState(false);
  const refusal = refusalOf(new URLSearchParams(window.location.search));
  const adding = window.location.pathname === ADD_PASSKEY;

  useEffect(() => {
    source.state().then(setState, (error: unknown) => {
      console.warn("Could not load the login state", error);
      setFailed(true);
    });
  }, [source]);

  // The form token ends with the login session or a sign-in in another tab; what is typed meanwhile stays (D-0220).
  const renew = useCallback(() => {
    source.state().then(
      (renewed) => {
        setState(renewed);
        setFailed(false);
      },
      (error: unknown) => {
        console.warn("Could not renew the login state", error);
      },
    );
  }, [source]);
  useEffect(() => {
    const onVisible = () => {
      if (document.visibilityState === "visible") renew();
    };
    document.addEventListener("visibilitychange", onVisible);
    return () => document.removeEventListener("visibilitychange", onVisible);
  }, [renew]);

  useEffect(() => {
    if (state?.step === "DONE" && !adding) window.location.replace(CONTINUE);
  }, [state, adding]);

  return (
    <RenewContext.Provider value={renew}>
      <BrandedPage>
        {failed ? (
          <Note tone="danger" icon={TriangleAlert}>
            {t("unavailable")}
          </Note>
        ) : state === null || (state.step === "DONE" && !adding) ? (
          <div aria-busy="true" className="h-40" />
        ) : state.step === "DONE" ? (
          <AddPasskey csrf={state.csrf} />
        ) : state.step === "CREDENTIALS" ? (
          <Credentials csrf={state.csrf} refusal={refusal} />
        ) : state.step === "TOTP" ? (
          <TotpCode csrf={state.csrf} refusal={refusal} leave={source.leave} />
        ) : state.step === "PASSKEY" ? (
          <PasskeyFactor csrf={state.csrf} leave={source.leave} />
        ) : (
          <Enrolment
            csrf={state.csrf}
            refusal={ofSetup(refusal)}
            source={source}
          />
        )}
      </BrandedPage>
    </RenewContext.Provider>
  );
}

function Heading({
  title,
  description,
}: {
  title: string;
  description: string;
}) {
  return (
    <div className="mb-5">
      <h1 className="text-title">{title}</h1>
      <p className="mt-1 text-text-2">{description}</p>
    </div>
  );
}

function CsrfField({ csrf }: { csrf: LoginCsrf }) {
  return <input type="hidden" name={csrf.parameterName} value={csrf.token} />;
}

/** A step's buttons at its end: the way back on the left, the one that goes on on the right. */
function StepActions({
  secondary,
  children,
}: {
  secondary?: ReactNode;
  children?: ReactNode;
}) {
  return (
    <div className="mt-2 flex items-center gap-2">
      {secondary}
      <span className="flex-1" />
      {children}
    </div>
  );
}

/** Read out as it appears; its field names it through the id. */
function Problem({ id, children }: { id?: string; children: ReactNode }) {
  return (
    <div id={id} role="alert">
      <Note tone="danger" icon={TriangleAlert}>
        {children}
      </Note>
    </div>
  );
}

function usePasskey(task: () => Promise<void>) {
  const { t } = useTranslation("login");
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<PasskeyProblem | null>(null);
  const renew = useContext(RenewContext);
  const run = () => {
    setBusy(true);
    setProblem(null);
    task().catch((error: unknown) => {
      console.error("A passkey step failed", error);
      const reason = passkeyProblemOf(error);
      setProblem(reason);
      setBusy(false);
      if (reason === "expired") renew();
    });
  };
  return {
    busy,
    problem: problem === null ? null : t(`problems.${problem}`),
    run,
  };
}

function Credentials({
  csrf,
  refusal,
}: {
  csrf: LoginCsrf;
  refusal: Refusal | null;
}) {
  const { t } = useTranslation("login");
  const problemId = useId();
  const passkey = usePasskey(async () =>
    window.location.assign(await signInWithPasskey(csrf)),
  );
  return (
    <form method="post" action="/login" className="flex flex-col gap-4">
      <Heading
        title={t("credentials.title")}
        description={t("credentials.description")}
      />
      {refusal === null ? null : (
        <Problem id={problemId}>{t(`credentials.${refusal}`)}</Problem>
      )}
      {passkey.problem === null ? null : (
        <Problem>{t("passkey.failed", { detail: passkey.problem })}</Problem>
      )}
      <Field label={t("credentials.username")}>
        {(control) => (
          <Input
            {...control}
            {...refusedField(refusal, problemId)}
            name="username"
            autoComplete="username webauthn"
            required
            autoFocus
          />
        )}
      </Field>
      <Field label={t("credentials.password")}>
        {(control) => (
          <Input
            {...control}
            {...refusedField(refusal, problemId)}
            name="password"
            type="password"
            autoComplete="current-password"
            required
          />
        )}
      </Field>
      <CsrfField csrf={csrf} />
      <StepActions>
        <Button icon={KeyRound} loading={passkey.busy} onClick={passkey.run}>
          {t("credentials.passkey")}
        </Button>
        <Button type="submit" kind="primary">
          {t("credentials.submit")}
        </Button>
      </StepActions>
    </form>
  );
}

/** Ties what was entered wrong to why it was refused; nothing is wrong with a field that only came too late. */
function refusedField(refusal: Refusal | null, problemId: string) {
  return refusal === "error"
    ? { "aria-invalid": true as const, "aria-describedby": problemId }
    : {};
}

function CodeForm({
  action,
  csrf,
  label,
  submit,
  refused = {},
  secondary,
}: {
  action: string;
  csrf: LoginCsrf;
  label: string;
  submit: string;
  refused?: ReturnType<typeof refusedField>;
  secondary?: ReactNode;
}) {
  return (
    <form method="post" action={action} className="flex flex-col gap-4">
      <Field label={label}>
        {(control) => (
          <Input
            {...control}
            {...refused}
            name="code"
            inputMode="numeric"
            autoComplete="one-time-code"
            pattern="[0-9]*"
            required
            autoFocus
            mono
          />
        )}
      </Field>
      <CsrfField csrf={csrf} />
      <StepActions secondary={secondary}>
        <Button type="submit" kind="primary">
          {submit}
        </Button>
      </StepActions>
    </form>
  );
}

/** The way back from a step that only the account's owner can pass, to the sign-in page for another account. */
function useOtherAccount(leave: () => Promise<void>) {
  const { t } = useTranslation("login");
  const [leaving, setLeaving] = useState(false);
  const [failed, setFailed] = useState(false);
  return {
    problem: failed ? <Problem>{t("unavailable")}</Problem> : null,
    button: (
      <Button
        kind="ghost"
        icon={ArrowLeft}
        loading={leaving}
        onClick={() => {
          setLeaving(true);
          setFailed(false);
          leave().then(
            () => window.location.replace(LOGIN),
            (error: unknown) => {
              console.warn("Could not end the login session", error);
              setLeaving(false);
              setFailed(true);
            },
          );
        }}
      >
        {t("otherAccount")}
      </Button>
    ),
  };
}

interface FactorProps {
  csrf: LoginCsrf;
  leave: LoginSource["leave"];
}

function TotpCode({
  csrf,
  refusal,
  leave,
}: FactorProps & { refusal: Refusal | null }) {
  const { t } = useTranslation("login");
  const problemId = useId();
  const other = useOtherAccount(leave);
  return (
    <div className="flex flex-col gap-4">
      <Heading title={t("totp.title")} description={t("totp.description")} />
      {other.problem}
      {refusal === null ? null : (
        <Problem id={problemId}>{t(`totp.${refusal}`)}</Problem>
      )}
      <CodeForm
        action="/login/mfa/totp"
        csrf={csrf}
        label={t("totp.code")}
        submit={t("totp.submit")}
        refused={refusedField(refusal, problemId)}
        secondary={other.button}
      />
    </div>
  );
}

function PasskeyFactor({ csrf, leave }: FactorProps) {
  const { t } = useTranslation("login");
  const other = useOtherAccount(leave);
  const passkey = usePasskey(async () =>
    window.location.assign(await signInWithPasskey(csrf)),
  );
  return (
    <div className="flex flex-col gap-4">
      <Heading
        title={t("passkey.title")}
        description={t("passkey.description")}
      />
      {other.problem}
      {passkey.problem === null ? null : (
        <Problem>{t("passkey.failed", { detail: passkey.problem })}</Problem>
      )}
      <StepActions secondary={other.button}>
        <Button
          kind="primary"
          icon={Fingerprint}
          loading={passkey.busy}
          onClick={passkey.run}
          autoFocus
        >
          {t("passkey.use")}
        </Button>
      </StepActions>
    </div>
  );
}

function Enrolment({
  csrf,
  refusal,
  source,
}: {
  csrf: LoginCsrf;
  refusal: SetupRefusal | null;
  source: LoginSource;
}) {
  const { t } = useTranslation("login");
  // A refused code comes back with ?error, so the authenticator choice is reopened.
  const [choice, setChoice] = useState<"app" | "passkey" | null>(
    refusal === null ? null : "app",
  );
  const other = useOtherAccount(source.leave);
  const back = (
    <Button kind="ghost" icon={ArrowLeft} onClick={() => setChoice(null)}>
      {t("enrol.back")}
    </Button>
  );
  return (
    <>
      <Heading title={t("enrol.title")} description={t("enrol.description")} />
      {choice === null ? (
        <div className="flex flex-col gap-2">
          <Choice
            icon={Smartphone}
            title={t("enrol.app")}
            description={t("enrol.appDescription")}
            onPress={() => setChoice("app")}
          />
          <Choice
            icon={Fingerprint}
            title={t("enrol.passkey")}
            description={t("enrol.passkeyDescription")}
            onPress={() => setChoice("passkey")}
          />
          {other.problem}
          <StepActions secondary={other.button} />
        </div>
      ) : choice === "app" ? (
        <AuthenticatorSetup
          csrf={csrf}
          refusal={refusal}
          source={source}
          back={back}
        />
      ) : (
        <PasskeySetup
          csrf={csrf}
          back={back}
          // With a passkey, a password login still owes a passkey sign-in (D-0097), so it signs in at once; when that
          // does not work out, the page loads again and asks for the passkey there is now.
          onRegistered={() =>
            signInWithPasskey(csrf).then(
              (url) => window.location.assign(url),
              (error: unknown) => {
                console.warn("The new passkey did not sign in", error);
                window.location.reload();
              },
            )
          }
        />
      )}
    </>
  );
}

function Choice({
  icon: Icon,
  title,
  description,
  onPress,
}: {
  icon: typeof Smartphone;
  title: string;
  description: string;
  onPress: () => void;
}) {
  return (
    <button
      type="button"
      onClick={onPress}
      className="flex cursor-pointer items-start gap-3 rounded-control border border-border bg-surface p-3 text-left shadow-raised hover:bg-surface-2"
    >
      <span
        aria-hidden="true"
        className="grid size-9 shrink-0 place-items-center rounded-control bg-accent-soft text-accent"
      >
        <Icon size={18} strokeWidth={1.75} />
      </span>
      <span className="flex flex-col">
        <span className="font-label">{title}</span>
        <span className="text-small text-text-2">{description}</span>
      </span>
    </button>
  );
}

function AuthenticatorSetup({
  csrf,
  refusal,
  source,
  back,
}: {
  csrf: LoginCsrf;
  refusal: SetupRefusal | null;
  source: LoginSource;
  back: ReactNode;
}) {
  const { t } = useTranslation("login");
  const problemId = useId();
  const [setup, setSetup] = useState<TotpSetup | null>(null);
  const [failed, setFailed] = useState(false);
  const renew = useContext(RenewContext);
  useEffect(() => {
    source.totpSetup().then(setSetup, (error: unknown) => {
      console.warn("Could not start the authenticator setup", error);
      // They have an authenticator by now, as from another tab, so another step is due.
      if (statusOf(error) === HttpStatus.CONFLICT) renew();
      else setFailed(true);
    });
  }, [source, renew]);
  // Whoever is held back gets no new secret either, and hears why.
  if (failed)
    return (
      <Problem>
        {t(refusal === "limited" ? "enrol.limited" : "unavailable")}
      </Problem>
    );
  if (setup === null) return <div aria-busy="true" className="h-60" />;
  return (
    <div className="flex flex-col gap-4">
      {refusal === null ? null : (
        <Problem id={problemId}>{t(`enrol.${refusal}`)}</Problem>
      )}
      <p className="text-text-2">{t("enrol.scan")}</p>
      <div className="flex justify-center">
        <QrCode value={setup.uri} label={t("enrol.scan")} />
      </div>
      <CopyField value={setup.secret} label={t("enrol.secret")} />
      <CodeForm
        action="/login/mfa/totp-setup"
        csrf={csrf}
        label={t("enrol.code")}
        submit={t("enrol.confirm")}
        refused={refusedField(refusal, problemId)}
        secondary={back}
      />
    </div>
  );
}

/** A signed-in user adds a passkey from their account page, then goes back to it (D-0218). */
function AddPasskey({ csrf }: { csrf: LoginCsrf }) {
  const { t } = useTranslation("login");
  return (
    <>
      <Heading title={t("add.title")} description={t("add.description")} />
      <PasskeySetup
        csrf={csrf}
        back={
          <Button kind="ghost" onClick={() => window.location.assign(ACCOUNT)}>
            {t("add.back")}
          </Button>
        }
        onRegistered={async () => window.location.assign(ACCOUNT)}
      />
    </>
  );
}

function PasskeySetup({
  csrf,
  back,
  onRegistered,
}: {
  csrf: LoginCsrf;
  back: ReactNode;
  onRegistered: () => Promise<void>;
}) {
  const { t } = useTranslation("login");
  const [label, setLabel] = useState("");
  const passkey = usePasskey(async () => {
    await registerPasskey(csrf, label.trim());
    await onRegistered();
  });
  const check = useCheck(
    { label: label.trim() === "" ? t("enrol.labelMissing") : undefined },
    passkey.run,
  );
  return (
    <CheckedForm check={check} className="flex flex-col gap-4">
      {passkey.problem === null ? null : (
        <Problem>{t("enrol.failed", { detail: passkey.problem })}</Problem>
      )}
      <CheckedField
        name="label"
        label={t("enrol.label")}
        hint={t("enrol.labelHint")}
      >
        {(control) => (
          <Input
            {...control}
            value={label}
            onChange={(event) => setLabel(event.target.value)}
            // The API refuses longer names only after the device made the passkey.
            maxLength={meRenamePasskeyBodyLabelMax}
            autoFocus
          />
        )}
      </CheckedField>
      <StepActions secondary={back}>
        <Button
          type="submit"
          kind="primary"
          icon={Fingerprint}
          loading={passkey.busy}
        >
          {t("enrol.register")}
        </Button>
      </StepActions>
    </CheckedForm>
  );
}
