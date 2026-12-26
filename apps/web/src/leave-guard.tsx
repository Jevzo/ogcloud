import { ConfirmDialog } from "@ogcloud/ui";
import { useBlocker } from "@tanstack/react-router";
import { useCallback, useEffect, useRef } from "react";

interface LeaveGuardProps {
  /** Asked as somebody is about to leave, so it may read a ref. */
  when: () => boolean;
  title: string;
  description: string;
  confirmLabel: string;
}

/** Asks before leaving a page that would lose something; closing the tab gets the browser's own question. */
export function LeaveGuard({
  when,
  title,
  description,
  confirmLabel,
}: LeaveGuardProps) {
  const blocker = useBlocker({
    shouldBlockFn: when,
    enableBeforeUnload: when,
    withResolver: true,
  });
  return (
    <ConfirmDialog
      open={blocker.status === "blocked"}
      onOpenChange={(open) => (open ? undefined : blocker.reset?.())}
      title={title}
      description={description}
      confirmLabel={confirmLabel}
      danger
      onConfirm={() => blocker.proceed?.()}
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
