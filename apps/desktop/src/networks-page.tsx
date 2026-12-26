import { Button, Card, EmptyState, PageHeader } from "@ogcloud/ui";
import { Network as NetworkIcon, Plus } from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { AddNetworkDialog } from "./add-network-dialog.tsx";
import { app, type Network } from "./app.ts";
import { useFailureToast } from "./failure-toast.ts";
import { NetworkRow } from "./network-row.tsx";

/** The networks this computer knows, each opened in a window of its own. */
export function NetworksPage() {
  const { t } = useTranslation("desktop");
  const failed = useFailureToast();
  const [networks, setNetworks] = useState<Network[]>();
  const [adding, setAdding] = useState(false);

  const reload = useCallback(
    () => app.networks().then(setNetworks, failed),
    [failed],
  );
  useEffect(() => void reload(), [reload]);

  // It comes from the app's memory, so there is no wait worth showing.
  if (networks === undefined) return null;
  const add = (
    <Button kind="primary" icon={Plus} onClick={() => setAdding(true)}>
      {t("networks.add.action")}
    </Button>
  );
  const none = networks.length === 0;
  return (
    <main className="flex min-h-screen flex-col gap-6 px-6 pt-5 pb-8">
      <PageHeader
        title={t("networks.title")}
        actions={none ? undefined : add}
      />
      {none ? (
        <EmptyState
          icon={NetworkIcon}
          title={t("networks.none")}
          description={t("networks.noneHint")}
          action={add}
        />
      ) : (
        <Card flush>
          <ul>
            {networks.map((network) => (
              <NetworkRow
                key={network.id}
                network={network}
                onChanged={reload}
              />
            ))}
          </ul>
        </Card>
      )}
      <AddNetworkDialog
        open={adding}
        onOpenChange={setAdding}
        onAdded={(network) => {
          void reload();
          app.openNetwork(network.id).catch(failed);
        }}
      />
    </main>
  );
}
