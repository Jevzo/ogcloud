import type { AuthSession } from "@ogcloud/auth";
import { useToast } from "@ogcloud/ui";
import { createContext, useCallback, useContext } from "react";
import { useTranslation } from "react-i18next";
import { forgetRecent } from "./shell/recent.ts";

/** The signed-in session, or none in mocks mode, where nothing signs in. */
export const SessionContext = createContext<AuthSession | null>(null);

export function useSession(): AuthSession | null {
  return useContext(SessionContext);
}

/** Ends this device's login and the API's login session, then reloads the dashboard; says so when that fails. */
export function useSignOut(): () => Promise<void> {
  const { t } = useTranslation("web");
  const session = useSession();
  const toast = useToast();
  return useCallback(async () => {
    if (session === null) return;
    try {
      const next = await session.signOut();
      forgetRecent();
      window.location.assign(next);
    } catch (error) {
      console.warn("Signing out failed", error);
      toast({ message: t("shell.signOutFailed") });
    }
  }, [session, t, toast]);
}
