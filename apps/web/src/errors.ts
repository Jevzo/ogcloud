import { ApiError } from "@ogcloud/api-client";
import { DesktopFailure, SignInRequired, Unreachable } from "@ogcloud/auth";
import {
  type MoreRows,
  type Press,
  type TableFailure,
  type ToastOptions,
  useClearToast,
  useToast,
} from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import type { TFunction } from "i18next";
import { useCallback, useId } from "react";
import { useTranslation } from "react-i18next";
import { demoMode } from "./demo/mode.ts";
import { HttpStatus, ModrinthUnavailable, statusOf } from "./http.ts";
import type { Loaded } from "./paged.ts";
import { refreshAudit } from "./queries.ts";
import { rightName } from "./rights.ts";
import { useSession, useSignIn } from "./session-context.ts";

// How the API refuses a call for want of a permission, any one of those it names (AccessControl.kt).
const MISSING_RIGHT = /^Requires (.+)$/;
const EITHER = " or ";

/**
 * The API's own words for a failure, when it sent a ProblemDetail; a fault of its own has a bare title at most. A
 * permission the role lacks goes by its name in the role's settings.
 */
function problemOf(error: unknown, t: TFunction<"web">): string | undefined {
  if (!(error instanceof ApiError)) return undefined;
  const { status, problem } = error;
  const missing =
    status === HttpStatus.FORBIDDEN
      ? problem?.detail?.match(MISSING_RIGHT)?.[1]
      : undefined;
  if (missing !== undefined)
    return t("errors.missingRight", {
      rights: missing.split(EITHER).map((right) => rightName(right, t)),
    });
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
    problemOf(error, t) ??
    (cause === undefined ? technicalOf(error) : t(`errors.cause.${cause}`))
  );
}

/** Why an action failed, in the API's own words when it sent a ProblemDetail. */
export function refusalOf(error: unknown, t: TFunction<"web">): string {
  const cause = causeOf(error);
  return (
    problemOf(error, t) ??
    t(cause === undefined ? "errors.action" : `errors.cause.${cause}`)
  );
}

/** A list's load failure as the data table shows it, or none while the list loaded. */
export function loadFailure(
  list: { error: unknown; refetch: Press },
  t: TFunction<"web">,
): TableFailure | undefined {
  if (list.error === null || list.error === undefined) return undefined;
  return {
    message: messageOf(list.error, t),
    // What a role may not read, it may not read a second time either.
    ...(statusOf(list.error) === HttpStatus.FORBIDDEN
      ? {}
      : { retry: list.refetch }),
  };
}

/** The rest of a list as the data table asks for it, or none once all of it is there. */
export function moreRows(
  { more }: Pick<Loaded<unknown>, "more">,
  t: TFunction<"web">,
): MoreRows | undefined {
  if (more === undefined) return undefined;
  const { error, ...rest } = more;
  return {
    ...rest,
    failure:
      error === null
        ? undefined
        : t("errors.load", { detail: messageOf(error, t) }),
  };
}

interface Failed {
  /** The action, whose next toast then takes this one's place. */
  about?: string;
  /** The name of the record it was for, which the message says where the reason does not. */
  record?: string | undefined;
}

/**
 * Says why an action failed and logs the cause. One that finds the login gone offers to sign in rather than leave at
 * once: the page may hold unsaved edits.
 */
export function useFailureToast(): (error: unknown, of?: Failed) => void {
  const { t } = useTranslation("web");
  const toast = useToast();
  const session = useSession();
  const signIn = useSignIn();
  return useCallback(
    function failed(error: unknown, of: Failed = {}) {
      console.error("An action failed", error);
      const { record, ...about } = of;
      const reason = refusalOf(error, t);
      toast({
        ...about,
        ofPage: true,
        message:
          record === undefined || reason.includes(record)
            ? reason
            : t("errors.ofRecord", { record, reason }),
        // The demo refuses whatever it does not play along with, which is nobody's fault.
        tone:
          demoMode && statusOf(error) === HttpStatus.FORBIDDEN
            ? "info"
            : "danger",
        ...(causeOf(error) === "signedOut" && session !== null
          ? {
              action: {
                label: t("signIn.action"),
                onPress: () =>
                  void signIn().catch((refused) => failed(refused, of)),
              },
            }
          : {}),
      });
    },
    [t, toast, session, signIn],
  );
}

export interface SendOptions<A, R> {
  /** The toast once it worked; none where the page shows it anyway. */
  done?: Said | ((answer: R, sent: A) => Said | undefined);
  /** What follows once it worked, such as leaving the page. */
  onDone?: (answer: R, sent: A) => void;
  /**
   * The name of the record it changes, where one page can send it for several: what is said about one then leaves what
   * was said about another, and a failure says which it was.
   */
  record?: ((sent: A) => string) | undefined;
}
type Said = string | Omit<ToastOptions, "about">;

/**
 * Sends a change and says how it went; a failure's message goes once the same is tried again. It answers whether it
 * worked and never rejects, which is what a button waits for, and a dialog that stays open for another try.
 */
export function useSend<A, R>(
  mutate: (sent: A) => Promise<R>,
  { done, onDone, record }: SendOptions<A, R> = {},
): (sent: A) => Promise<boolean> {
  const toast = useToast();
  const clear = useClearToast();
  const failed = useFailureToast();
  const client = useQueryClient();
  const action = useId();
  return async (sent) => {
    const name = record?.(sent);
    const about = name === undefined ? action : `${action} ${name}`;
    clear(about);
    let answer: R;
    try {
      answer = await mutate(sent);
    } catch (error) {
      failed(error, { about, record: name });
      return false;
    }
    refreshAudit(client);
    const said = typeof done === "function" ? done(answer, sent) : done;
    if (said !== undefined)
      toast({
        ...(typeof said === "string" ? { message: said } : said),
        about,
      });
    onDone?.(answer, sent);
    return true;
  };
}
