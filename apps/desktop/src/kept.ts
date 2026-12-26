import { useEffect, useState } from "react";
import { useFailureToast } from "./failure-toast.ts";

/** What the app's Rust side knows, read again whenever it says that this has changed; undefined until it was read once. */
export function useKept<T>(
  read: () => Promise<T>,
  onChanged: (changed: () => void) => Promise<() => void>,
): T | undefined {
  const failed = useFailureToast();
  const [value, setValue] = useState<T>();
  useEffect(() => {
    const again = () => void read().then(setValue, failed);
    // Read once more when it listens, for what changed in between.
    const listening = onChanged(again);
    listening.then(again, failed);
    return () => void listening.then((stop) => stop(), failed);
  }, [read, onChanged, failed]);
  return value;
}
