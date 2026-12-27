import { app } from "./app.ts";
import { useKept } from "./kept.ts";
import { NetworksPage } from "./networks-page.tsx";
import { useOwnPage } from "./own-page.ts";
import { SettingsPage } from "./settings-page.tsx";
import { UpdateNote } from "./update-note.tsx";

/** The window of the app's own pages, which all show the networks as they are right now. */
export function OwnPages() {
  const page = useOwnPage();
  const networks = useKept(app.networks, app.onNetworksChanged);
  // They come from the app's memory, so there is no wait worth showing.
  if (networks === undefined) return null;
  return (
    <main className="flex min-h-screen flex-col gap-6 px-6 pt-5 pb-8">
      <UpdateNote />
      {page === "settings" ? (
        <SettingsPage networks={networks} />
      ) : (
        <NetworksPage networks={networks} />
      )}
    </main>
  );
}
