import { useCallback, useRef, useState } from "react";

/** What a press starts; one that takes a while answers its promise. */
export type Press = () => unknown;

/**
 * Runs what a control starts. While its promise is open the control is busy and nothing else starts from it, so a slow
 * action is neither sent twice nor left without a sign that it runs.
 */
export function usePending(): { busy: boolean; run: (press: Press) => void } {
  const [busy, setBusy] = useState(false);
  // At once, which the state is not: two presses can come before the next drawing.
  const running = useRef(false);
  const run = useCallback((press: Press) => {
    if (running.current) return;
    const answer = press();
    if (!(answer instanceof Promise)) return;
    running.current = true;
    setBusy(true);
    void answer.finally(() => {
      running.current = false;
      setBusy(false);
    });
  }, []);
  return { busy, run };
}
