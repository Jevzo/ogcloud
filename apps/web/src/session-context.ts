import { DesktopLogin, type Login } from "@ogcloud/auth";
import { useToast } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { createContext, useCallback, useContext } from "react";
import { useTranslation } from "react-i18next";
import { signIn } from "./auth.ts";
import { WEBSITE } from "./demo/links.ts";
import { demoMode } from "./demo/mode.ts";
import { forgetRecent } from "./shell/recent.ts";

/** The dashboard's login, or none in mocks mode and in the demo, where nothing signs in. */
export const SessionContext = createContext<Login | null>(null);

export function useSession(): Login | null {
  return useContext(SessionContext);
}

/**
 * Signs in and comes back to this page. The desktop app signs in through another program, so its page stays, unsaved
 * edits included, and only asks again for what it shows.
 */
export function useSignIn(): () => Promise<void> {
  const session = useSession();
  const queries = useQueryClient();
  return useCallback(async () => {
    if (session === null) return;
    if (!(session instanceof DesktopLogin)) return signIn(session);
    return signIn(session, () => {
      // Somebody else may have signed in: what earlier pages left behind is not theirs.
      queries.removeQueries({ type: "inactive" });
      void queries.invalidateQueries();
    });
  }, [session, queries]);
}

/** Ends this device's login and the API's login session, then reloads the dashboard; says so when that fails. */
export function useSignOut(): () => Promise<void> {
  const { t } = useTranslation("web");
  const session = useSession();
  const toast = useToast();
  return useCallback(async () => {
    if (demoMode) window.location.assign(WEBSITE);
    if (session === null) return;
    try {
      const next = await session.signOut();
      forgetRecent();
      window.location.assign(next);
    } catch (error) {
      console.warn("Signing out failed", error);
      toast({
        message: t("shell.signOutFailed"),
        tone: "danger",
        ofPage: true,
      });
    }
  }, [session, t, toast]);
}
