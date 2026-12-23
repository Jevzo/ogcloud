import type { RuntimeProfileView } from "@ogcloud/api-client";
import { Button, Card } from "@ogcloud/ui";
import { Package, PackagePlus } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { ImportDialog } from "./import-dialog.tsx";
import { type PackChoice, packName } from "./pack-import.ts";

interface NewGroupPackProps {
  profile: RuntimeProfileView;
  pack: PackChoice | undefined;
  onPackChange: (pack: PackChoice | undefined) => void;
}

/** The modpack a new Fabric or NeoForge group starts from, if any. */
export function NewGroupPack({
  profile,
  pack,
  onPackChange,
}: NewGroupPackProps) {
  const { t } = useTranslation("web");
  const [picking, setPicking] = useState(false);
  return (
    <Card title={t("groups.create.pack.title")}>
      <div className="flex flex-col items-start gap-3">
        <p className="text-text-2">
          {pack === undefined
            ? t("groups.create.pack.none")
            : t("groups.create.pack.maintenance")}
        </p>
        {pack === undefined ? (
          <Button icon={PackagePlus} onClick={() => setPicking(true)}>
            {t("groups.create.pack.choose")}
          </Button>
        ) : (
          <div className="flex w-full items-center gap-3 rounded-control border border-border bg-surface-2 py-2 pr-2 pl-3">
            <Package
              aria-hidden="true"
              size={16}
              strokeWidth={1.75}
              className="shrink-0 text-text-3"
            />
            <span className="min-w-0 flex-1 truncate font-label">
              {packName(pack)}
            </span>
            <Button size="sm" onClick={() => setPicking(true)}>
              {t("templates.import.change")}
            </Button>
            <Button
              size="sm"
              kind="ghost"
              onClick={() => onPackChange(undefined)}
            >
              {t("groups.create.pack.remove")}
            </Button>
          </div>
        )}
      </div>
      <ImportDialog
        open={picking}
        onOpenChange={setPicking}
        profile={profile}
        submitLabel={t("groups.create.pack.use")}
        onPick={onPackChange}
      />
    </Card>
  );
}
