import { Badge, Button, ConfirmDialog, Menu, type Tone } from "@ogcloud/ui";
import {
  CircleCheck,
  CloudOff,
  Construction,
  Ellipsis,
  LoaderCircle,
  LogOut,
  type LucideIcon,
  Pencil,
  Trash2,
  TriangleAlert,
} from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { app, type ListedNetwork, type Standing } from "./app.ts";
import { useFailureToast } from "./failure-toast.ts";
import { RenameNetworkDialog } from "./rename-network-dialog.tsx";

const STANDINGS: Record<Standing["state"], { tone: Tone; icon: LucideIcon }> = {
  connecting: { tone: "neutral", icon: LoaderCircle },
  signedOut: { tone: "neutral", icon: LogOut },
  lost: { tone: "danger", icon: CloudOff },
  online: { tone: "success", icon: CircleCheck },
  maintenance: { tone: "warning", icon: Construction },
  problems: { tone: "warning", icon: TriangleAlert },
};

interface NetworkRowProps {
  network: ListedNetwork;
}

export function NetworkRow({ network }: NetworkRowProps) {
  const { t } = useTranslation("desktop");
  const failed = useFailureToast();
  const [asking, setAsking] = useState<"rename" | "remove">();
  const { id, name, origin, standing } = network;
  const asks = (dialog: "rename" | "remove") => ({
    open: asking === dialog,
    onOpenChange: (open: boolean) => setAsking(open ? dialog : undefined),
  });
  return (
    <li className="relative flex items-center gap-3 border-border-subtle border-b px-4 py-3 last:border-b-0 hover:bg-surface-2">
      <div className="min-w-0 flex-1">
        <div className="truncate font-label">{name}</div>
        <div className="truncate font-mono text-small text-text-3">
          {origin.replace("https://", "")}
        </div>
      </div>
      <Badge {...STANDINGS[standing.state]}>{standing.text}</Badge>
      {/* The button's own hit area is the whole row; only the menu lies above it. */}
      <Button
        size="sm"
        aria-label={t("networks.openNamed", { name })}
        onClick={() => app.openNetwork(id).catch(failed)}
        className="after:absolute after:inset-0"
      >
        {t("networks.open")}
      </Button>
      <div className="relative">
        <Menu
          trigger={
            <Button kind="ghost" size="sm" icon={Ellipsis} iconOnly>
              {t("networks.more", { name })}
            </Button>
          }
          groups={[
            [
              {
                label: t("networks.rename.action"),
                icon: Pencil,
                onSelect: () => setAsking("rename"),
              },
            ],
            [
              {
                label: t("networks.remove.action"),
                icon: Trash2,
                onSelect: () => setAsking("remove"),
                danger: true,
              },
            ],
          ]}
        />
      </div>
      <RenameNetworkDialog {...asks("rename")} network={network} />
      <ConfirmDialog
        {...asks("remove")}
        title={t("networks.remove.title", { name })}
        description={t("networks.remove.description")}
        confirmLabel={t("networks.remove.action")}
        danger
        onConfirm={async () => {
          try {
            await app.removeNetwork(id);
          } catch (error) {
            failed(error);
            throw error;
          }
        }}
      />
    </li>
  );
}
