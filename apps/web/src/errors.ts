import { ApiError } from "@ogcloud/api-client";
import { DesktopFailure, SignInRequired, Unreachable } from "@ogcloud/auth";
import { type TableFailure, useToast } from "@ogcloud/ui";
import type { TFunction } from "i18next";
import { useCallback } from "react";
import { useTranslation } from "react-i18next";
import { demoMode } from "./demo/mode.ts";
import { HttpStatus, ModrinthUnavailable, statusOf } from "./http.ts";
import { useSession, useSignIn } from "./session-context.ts";

/** The API's own words for a failure, when it sent a ProblemDetail; a fault of its own has a bare title at most. */
export function problemOf(error: unknown): string | undefined {
  if (!(error instanceof ApiError)) return undefined;
  const { status, problem } = error;
  return (
    problem?.detail ??
    (status < HttpStatus.SERVER_ERROR ? problem?.title : undefined)
  );
}

/** What kept an answer from coming, for failures the API could not put into words itself. */
type Cause =
  | "signedOut"
  | "unreachable"
  | "modrinth"
  | "tooMany"
  | "server"
  | DesktopCause;

const DESKTOP_CAUSES = ["noBrowser", "passwordStore", "timedOut"] as const;
type DesktopCause = (typeof DESKTOP_CAUSES)[number];

export function causeOf(error: unknown): Cause | undefined {
  if (error instanceof SignInRequired) return "signedOut";
  if (error instanceof Unreachable) return "unreachable";
  if (error instanceof ModrinthUnavailable) return "modrinth";
  if (error instanceof DesktopFailure)
    return DESKTOP_CAUSES.find((cause) => cause === error.kind);
  const status = statusOf(error) ?? 0;
  if (status === HttpStatus.TOO_MANY_REQUESTS) return "tooMany";
  return status >= HttpStatus.SERVER_ERROR ? "server" : undefined;
}

/** The failure as it was thrown, for whoever looks into it. */
export function technicalOf(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}

/** Why something failed, as plainly as the error tells. */
export function messageOf(error: unknown, t: TFunction<"web">): string {
  const cause = causeOf(error);
  return (
    problemOf(error) ??
    (cause === undefined ? technicalOf(error) : t(`errors.cause.${cause}`))
  );
}

/** Why an action failed, in the API's own words when it sent a ProblemDetail. */
export function refusalOf(error: unknown, t: TFunction<"web">): string {
  const cause = causeOf(error);
  return (
    problemOf(error) ??
    t(cause === undefined ? "errors.action" : `errors.cause.${cause}`)
  );
}

/** A list's load failure as the data table shows it, or none while the list loaded. */
export function loadFailure(
  list: { error: unknown; refetch: () => unknown },
  t: TFunction<"web">,
): TableFailure | undefined {
  if (list.error === null || list.error === undefined) return undefined;
  return {
    message: messageOf(list.error, t),
    retry: () => void list.refetch(),
  };
}

/**
 * Says why an action failed and logs the cause. One that finds the login gone offers to sign in rather than leave at
 * once: the page may hold unsaved edits.
 */
export function useFailureToast(): (error: unknown) => void {
  const { t } = useTranslation("web");
  const toast = useToast();
  const session = useSession();
  const signIn = useSignIn();
  return useCallback(
    function failed(error: unknown) {
      console.error("An action failed", error);
      toast({
        message: refusalOf(error, t),
        // The demo refuses whatever it does not play along with, which is nobody's fault.
        tone:
          demoMode && statusOf(error) === HttpStatus.FORBIDDEN
            ? "info"
            : "danger",
        ...(causeOf(error) === "signedOut" && session !== null
          ? {
              action: {
                label: t("signIn.action"),
                onPress: () => void signIn().catch(failed),
              },
            }
          : {}),
      });
    },
    [t, toast, session, signIn],
  );
}

/**
 * For confirmation dialogs: says why the action failed, then rejects, so the dialog stays open with what was typed and
 * the action can be tried again.
 */
export function useConfirmFailure(): (error: unknown) => never {
  const failed = useFailureToast();
  return useCallback(
    (error: unknown) => {
      failed(error);
      throw error;
    },
    [failed],
  );
}
