import { type AlertEvent, eventTicket } from "@ogcloud/api-client";
import {
  type ApiConnection,
  ApiConnectionContext,
  withToken,
} from "@ogcloud/api-client/react";
import { onlineManager, useQueryClient } from "@tanstack/react-query";
import {
  useContext,
  useEffect,
  useRef,
  useState,
  useSyncExternalStore,
} from "react";
import { gatherStale } from "./queries.ts";

export type LiveState = "connecting" | "connected" | "reconnecting" | "offline";

/** An alert as the event stream sends it; its type comes from the contract (D-0011). */
export type Alert = AlertEvent;

// Which cached reads each event makes stale (D-0105); counts that heartbeats change are refetched on their own timer.
const STALE_AFTER: Record<string, readonly string[]> = {
  server: ["/api/v1/servers", "/api/v1/overview", "/api/v1/groups"],
  job: ["/api/v1/jobs"],
  scaling: ["/api/v1/logs/scaling", "/api/v1/overview"],
  alert: ["/api/v1/overview", "/api/v1/groups"],
};
// A rollout sends many events a second; reading for each would use up the API's rate limit.
const READ_EVERY_MS = 1_000;
const FIRST_RETRY_MS = 1_000;
const LONGEST_RETRY_MS = 30_000;
// A stream that lasted this long ended with its token or its replica; one that breaks sooner is a failure.
const ENDS_NORMALLY_AFTER_MS = 10_000;

/** An alert event's data, or none when it is not the contract's shape; such an event is logged and skipped. */
function parseAlert(data: string): Alert | undefined {
  try {
    const value: unknown = JSON.parse(data);
    if (isAlert(value)) return value;
    console.error("Skipping an alert event of an unknown shape", value);
  } catch (error) {
    console.error("Skipping an alert event that is not JSON", error);
  }
  return undefined;
}

function isAlert(value: unknown): value is Alert {
  if (typeof value !== "object" || value === null) return false;
  const event = value as Record<string, unknown>;
  return (
    typeof event.subjectId === "string" &&
    typeof event.kind === "string" &&
    typeof event.severity === "string" &&
    typeof event.attributes === "object" &&
    event.attributes !== null
  );
}

async function openStream(connection: ApiConnection): Promise<EventSource> {
  const { data } = await withToken(connection, eventTicket);
  return new EventSource(
    `${connection.origin ?? ""}/api/v1/events?ticket=${encodeURIComponent(data.ticket)}`,
  );
}

/**
 * Keeps one event stream open while the app runs: each stream needs a fresh single-use ticket and ends with its access
 * token, every few minutes (D-0330). The next one then opens at once, and with a growing pause after failures;
 * delivery is at most once, so reconnects refetch (D-0105).
 * A browser that goes offline closes it and opens a new one as soon as it is back.
 */
export function useLiveEvents(
  enabled: boolean,
  onAlert: (alert: Alert) => void,
): LiveState {
  const connection = useContext(ApiConnectionContext);
  const client = useQueryClient();
  const [state, setState] = useState<LiveState>(
    enabled ? "connecting" : "connected",
  );

  const online = useSyncExternalStore(onlineManager.subscribe, () =>
    onlineManager.isOnline(),
  );

  // The pages read their data as they open; only what a stream missed has to be read again.
  const missed = useRef(false);

  useEffect(() => {
    if (connection === null || !enabled || !online) return;
    let stopped = false;
    let source: EventSource | undefined;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let pause = FIRST_RETRY_MS;
    const stale = gatherStale(client, READ_EVERY_MS);

    const reopen = () => {
      source?.close();
      if (!stopped) connect();
    };
    const retry = () => {
      source?.close();
      if (stopped) return;
      setState("reconnecting");
      timer = setTimeout(connect, pause);
      pause = Math.min(pause * 2, LONGEST_RETRY_MS);
    };
    const connect = () => {
      openStream(connection).then(
        (opened) => {
          if (stopped) {
            opened.close();
            return;
          }
          source = opened;
          let openedAt = Number.POSITIVE_INFINITY;
          opened.onopen = () => {
            openedAt = performance.now();
            setState("connected");
            pause = FIRST_RETRY_MS;
            if (missed.current) stale.add(Object.values(STALE_AFTER).flat());
            missed.current = false;
          };
          opened.onerror = () => {
            missed.current = true;
            if (performance.now() - openedAt < ENDS_NORMALLY_AFTER_MS) retry();
            else reopen();
          };
          for (const [name, prefixes] of Object.entries(STALE_AFTER)) {
            opened.addEventListener(name, (event) => {
              stale.add(prefixes);
              if (name !== "alert") return;
              const alert = parseAlert((event as MessageEvent<string>).data);
              if (alert !== undefined) onAlert(alert);
            });
          }
        },
        (error: unknown) => {
          console.warn("Could not open the event stream", error);
          missed.current = true;
          retry();
        },
      );
    };
    connect();
    return () => {
      stopped = true;
      missed.current = true;
      clearTimeout(timer);
      stale.stop();
      source?.close();
      setState("reconnecting");
    };
  }, [connection, client, enabled, online, onAlert]);

  return online ? state : "offline";
}
