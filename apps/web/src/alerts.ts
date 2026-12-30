import type { ToastTone } from "@ogcloud/ui";
import type { TFunction } from "i18next";
import {
  createContext,
  useCallback,
  useContext,
  useMemo,
  useState,
} from "react";
import type { Alert } from "./live.ts";

/** An alert from the event stream and when it arrived; alerts are not stored by the API (D-0105). */
export interface ReceivedAlert extends Alert {
  at: number;
}

export interface Alerts {
  alerts: readonly ReceivedAlert[];
  unseen: number;
  add: (alert: Alert) => void;
  markSeen: () => void;
}

// Alerts live only while the dashboard is open; the newest are kept.
const KEPT = 100;

export const AlertsContext = createContext<Alerts>({
  alerts: [],
  unseen: 0,
  add: () => undefined,
  markSeen: () => undefined,
});

const CRASH_LOOP_PAUSED = "group.crash-loop-paused";
const SAVE_FAILED = "group.save-failed";

/** How urgent an alert looks, in its toast and on Activity. */
export const ALERT_TONES: Record<Alert["severity"], ToastTone> = {
  INFO: "info",
  WARNING: "warning",
  CRITICAL: "danger",
};

/** The group an alert is about, or none for a kind this dashboard does not know. */
export const alertGroup = ({ kind, subjectId }: Alert): string | undefined =>
  kind === CRASH_LOOP_PAUSED || kind === SAVE_FAILED ? subjectId : undefined;

/** What an alert says, in the catalog's words where its kind has some. */
export function alertMessage(t: TFunction<"web">, alert: Alert): string {
  switch (alert.kind) {
    case CRASH_LOOP_PAUSED:
      return t("alerts.crashLoopPaused", { subject: alert.subjectId });
    case SAVE_FAILED:
      return t("alerts.saveFailed", {
        subject: alert.subjectId,
        reason: alert.attributes.reason,
      });
    default:
      return t("alerts.other", { kind: alert.kind, subject: alert.subjectId });
  }
}

export function useAlerts(): Alerts {
  return useContext(AlertsContext);
}

/** The shell's alert list: newest first, with how many arrived since Activity last showed them. */
export function useAlertList(now: () => number): Alerts {
  // `received` counts every alert ever added, so the badge keeps counting once the list is full.
  const [list, setList] = useState<{
    alerts: readonly ReceivedAlert[];
    received: number;
  }>({ alerts: [], received: 0 });
  const [seen, setSeen] = useState(0);
  const add = useCallback(
    (alert: Alert) =>
      setList((current) => ({
        alerts: [{ ...alert, at: now() }, ...current.alerts].slice(0, KEPT),
        received: current.received + 1,
      })),
    [now],
  );
  const markSeen = useCallback(() => setSeen(list.received), [list.received]);
  return useMemo(
    () => ({
      alerts: list.alerts,
      unseen: list.received - seen,
      add,
      markSeen,
    }),
    [list, seen, add, markSeen],
  );
}
