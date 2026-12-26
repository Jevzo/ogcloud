import { useEffect, useState } from "react";
import { app, type ListedNetwork } from "./app.ts";
import { useFailureToast } from "./failure-toast.ts";
import { NetworksPage } from "./networks-page.tsx";
import { useOwnPage } from "./own-page.ts";
import { SettingsPage } from "./settings-page.tsx";

/** The window of the app's own pages, which all show the networks as they are right now. */
export function OwnPages() {
  const page = useOwnPage();
  const networks = useNetworks();
  // They come from the app's memory, so there is no wait worth showing.
  if (networks === undefined) return null;
  return (
    <main className="flex min-h-screen flex-col gap-6 px-6 pt-5 pb-8">
      {page === "settings" ? (
        <SettingsPage networks={networks} />
      ) : (
        <NetworksPage networks={networks} />
      )}
    </main>
  );
}

function useNetworks(): readonly ListedNetwork[] | undefined {
  const failed = useFailureToast();
  const [networks, setNetworks] = useState<readonly ListedNetwork[]>();
  useEffect(() => {
    const read = () => void app.networks().then(setNetworks, failed);
    // Read once more when it listens, for what changed in between.
    const listening = app.onNetworksChanged(read);
    listening.then(read, failed);
    return () => void listening.then((stop) => stop(), failed);
  }, [failed]);
  return networks;
}
