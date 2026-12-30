import { useMeGet } from "@ogcloud/api-client/react";
import { DesktopLogin, SignInRequired } from "@ogcloud/auth";
import {
  Loading,
  PAGE_TITLE_ID,
  PageHeader,
  type ToastTone,
  useToast,
  Value,
} from "@ogcloud/ui";
import { Outlet, useLocation } from "@tanstack/react-router";
import { motion } from "motion/react";
import { useCallback, useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { AlertsContext, alertMessage, useAlertList } from "../alerts.ts";
import { DemoFoot } from "../demo/demo-foot.tsx";
import { demoMode } from "../demo/mode.ts";
import { type Alert, useLiveEvents } from "../live.ts";
import { missingFor, navItemOf, PRIMARY_PERMISSIONS } from "../navigation.ts";
import { MeContext } from "../permissions.ts";
import { placeholderMe } from "../placeholders.ts";
import {
  applyPreferences,
  type Preferences,
  PreferencesContext,
  readPreferences,
  writePreferences,
} from "../preferences.ts";
import { useSession } from "../session-context.ts";
import { AccountMenu } from "./account-menu.tsx";
import { CommandPalette } from "./command-palette.tsx";
import { Header } from "./header.tsx";
import { LinkRequired } from "./link-required.tsx";
import { NotAllowed } from "./no-page.tsx";
import { focusPage, usePage } from "./page-focus.ts";
import { LoginEnded, ShellFailure, SignedOut } from "./shell-failure.tsx";
import { Sidebar } from "./sidebar.tsx";

const ALERT_TONES: Record<Alert["severity"], ToastTone> = {
  INFO: "info",
  WARNING: "warning",
  CRITICAL: "danger",
};

/** Everything behind sign-in: the sidebar, the header with search and live state, and the page. */
export function AppShell() {
  const { t } = useTranslation("web");
  const session = useSession();
  const toast = useToast();
  const me = useMeGet();
  const { pathname } = useLocation();
  const [preferences, setPreferences] = useState<Preferences>(readPreferences);
  const [searching, setSearching] = useState(false);

  const alerts = useAlertList(Date.now);
  const onAlert = useCallback(
    (alert: Alert) => {
      alerts.add(alert);
      toast({
        message: alertMessage(t, alert),
        tone: ALERT_TONES[alert.severity],
      });
    },
    [t, toast, alerts.add],
  );
  const live = useLiveEvents(session !== null, onAlert);
  const changePreferences = useCallback((next: Preferences) => {
    setPreferences(next);
    writePreferences(next);
    applyPreferences(next);
  }, []);
  const preferenceState = useMemo(
    () => ({ preferences, change: changePreferences }),
    [preferences, changePreferences],
  );

  const section = navItemOf(pathname);
  const page = usePage(
    pathname,
    section === undefined ? undefined : t(`nav.${section.label}`),
  );

  if (me.isError && me.data === undefined) {
    return me.error instanceof SignInRequired ? (
      <SignedOut />
    ) : (
      <ShellFailure error={me.error} onRetry={() => void me.refetch()} />
    );
  }
  // Until the profile is in, the shell shows itself as skeletons; pages wait, since what they may load depends on it.
  const loading = me.data === undefined;
  const profile = me.data?.data ?? placeholderMe;
  if (!loading && profile.permissions.length === 0) {
    return <LinkRequired me={profile} />;
  }
  const missing = missingFor(pathname, profile.permissions);

  return (
    <AlertsContext.Provider value={alerts}>
      <MeContext.Provider value={profile}>
        <PreferencesContext.Provider value={preferenceState}>
          <div className="flex min-h-screen">
            <a
              href={`#${page.id}`}
              onClick={(event) => {
                event.preventDefault();
                focusPage();
              }}
              className="fixed top-2 left-2 z-50 not-focus:sr-only rounded-control border border-border bg-floating px-3 py-2 font-label shadow-popover"
            >
              {t("shell.skip")}
            </a>
            <Loading when={loading}>
              <Sidebar
                permissions={
                  loading ? PRIMARY_PERMISSIONS : profile.permissions
                }
                account={
                  <>
                    {demoMode ? <DemoFoot /> : null}
                    <AccountMenu me={profile} />
                  </>
                }
              />
            </Loading>
            <div className="page-ground flex min-w-0 flex-1 flex-col">
              <Header live={live} onSearch={() => setSearching(true)} />
              {me.error instanceof SignInRequired &&
              session instanceof DesktopLogin ? (
                <LoginEnded />
              ) : null}
              <motion.main
                key={pathname}
                {...page}
                aria-labelledby={PAGE_TITLE_ID}
                initial={{ opacity: 0, y: 8 }}
                animate={{ opacity: 1, y: 0 }}
                // Focused for the keyboard's and screen readers' sake; a ring around everything says nothing.
                className="flex-1 px-6 pt-5 pb-8 focus-visible:shadow-none focus-visible:outline-none"
              >
                {loading ? (
                  <Loading when>
                    <PageHeader
                      title={
                        // A list's name is known now; a detail page's subject is not.
                        section?.path === pathname ? (
                          t(`nav.${section.label}`)
                        ) : (
                          <Value>{placeholderMe.username}</Value>
                        )
                      }
                    />
                  </Loading>
                ) : missing === undefined ? (
                  <Outlet />
                ) : (
                  <NotAllowed missing={missing} />
                )}
              </motion.main>
            </div>
          </div>
          <CommandPalette
            open={searching}
            onOpenChange={setSearching}
            permissions={profile.permissions}
          />
        </PreferencesContext.Provider>
      </MeContext.Provider>
    </AlertsContext.Provider>
  );
}
