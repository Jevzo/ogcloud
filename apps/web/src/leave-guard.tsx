import { ConfirmDialog } from "@ogcloud/ui";
import { useBlocker } from "@tanstack/react-router";
import { useCallback, useEffect, useRef, useState } from "react";

interface LeaveGuardProps {
  /** Asked as somebody is about to leave, so it may read a ref. */
  when: () => boolean;
  title: string;
  description: string;
  confirmLabel: string;
}

/**
 * Asks before leaving a page that would lose something. Another tab or filter of the same page loses nothing, since its
 * forms stay. Closing the browser's tab gets its own question; the desktop app's windows have none, so there this asks
 * as well.
 */
export function LeaveGuard({
  when,
  title,
  description,
  confirmLabel,
}: LeaveGuardProps) {
  const blocker = useBlocker({
    shouldBlockFn: ({ current, next }) =>
      next.pathname !== current.pathname && when(),
    enableBeforeUnload: when,
    withResolver: true,
  });
  const [closing, setClosing] = useState(false);
  useEffect(
    () =>
      window.ogcloudDesktop?.guardClose(() => {
        const keepsOpen = when();
        setClosing(keepsOpen);
        return keepsOpen;
      }),
    [when],
  );
  const stay = () => {
    setClosing(false);
    blocker.reset?.();
  };
  return (
    <ConfirmDialog
      open={closing || blocker.status === "blocked"}
      onOpenChange={(open) => (open ? undefined : stay())}
      title={title}
      description={description}
      confirmLabel={confirmLabel}
      danger
      onConfirm={() =>
        closing ? window.ogcloudDesktop?.close() : blocker.proceed?.()
      }
    />
  );
}

/** A signal that aborts once the page is gone, for an upload nothing would show any more. */
export function useGoneSignal(): () => AbortSignal | undefined {
  const page = useRef<AbortController>(null);
  useEffect(() => {
    const controller = new AbortController();
    page.current = controller;
    return () => controller.abort();
  }, []);
  return useCallback(() => page.current?.signal, []);
}
