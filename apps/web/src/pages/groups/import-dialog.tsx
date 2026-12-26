import type { RuntimeProfileView } from "@ogcloud/api-client";
import { type ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionDialog, useOnOpen } from "../../action-dialog.tsx";
import type { PackChoice } from "./pack-import.ts";
import { PackPicker } from "./pack-picker.tsx";

interface ImportDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  profile: RuntimeProfileView;
  submitLabel: string;
  /** What happens to the pack, where the page behind does not say so. */
  effect?: ReactNode;
  onPick: (pack: PackChoice) => void;
}

/** Picks a modpack for a group. It closes at once: the import goes on in the group's templates. */
export function ImportDialog({
  open,
  onOpenChange,
  profile,
  submitLabel,
  effect,
  onPick,
}: ImportDialogProps) {
  const { t } = useTranslation("web");
  const [pack, setPack] = useState<PackChoice>();
  const [loading, setLoading] = useState(false);
  useOnOpen(open, () => setPack(undefined));
  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("templates.import.title")}
      className="w-[min(38rem,calc(100vw-2rem))]"
      submitLabel={submitLabel}
      problems={{
        pack: pack === undefined ? t("templates.import.pickPack") : undefined,
      }}
      disabled={loading}
      busy={false}
      onSubmit={() => {
        if (pack === undefined) return;
        onPick(pack);
        onOpenChange(false);
      }}
    >
      {effect}
      <PackPicker
        profile={profile}
        value={pack}
        onValueChange={setPack}
        onLoadingChange={setLoading}
      />
    </ActionDialog>
  );
}
