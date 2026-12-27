import { Button, Card, EmptyState, PageHeader } from "@ogcloud/ui";
import { Network as NetworkIcon, Plus, Settings } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { AddNetworkDialog } from "./add-network-dialog.tsx";
import { app, type ListedNetwork } from "./app.ts";
import { useFailureToast } from "./failure-toast.ts";
import { NetworkRow } from "./network-row.tsx";
import { showPage } from "./own-page.ts";

interface NetworksPageProps {
  networks: readonly ListedNetwork[];
}

/** The networks this computer knows, each opened in a window of its own. */
export function NetworksPage({ networks }: NetworksPageProps) {
  const { t } = useTranslation("desktop");
  const failed = useFailureToast();
  const [adding, setAdding] = useState(false);
  const add = (
    <Button kind="primary" icon={Plus} onClick={() => setAdding(true)}>
      {t("networks.add.action")}
    </Button>
  );
  const none = networks.length === 0;
  return (
    <>
      <PageHeader
        title={t("networks.title")}
        actions={
          <>
            <Button
              kind="ghost"
              icon={Settings}
              iconOnly
              onClick={() => showPage("settings")}
            >
              {t("settings.title")}
            </Button>
            {none ? null : add}
          </>
        }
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
              <NetworkRow key={network.id} network={network} />
            ))}
          </ul>
        </Card>
      )}
      <AddNetworkDialog
        open={adding}
        onOpenChange={setAdding}
        onAdded={(network) => app.openNetwork(network.id).catch(failed)}
      />
    </>
  );
}
