import type { RuntimeProfileView } from "@ogcloud/api-client";
import { ActionDialog, type Press, useOnOpen } from "@ogcloud/ui";
import { type ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";
import type { PackChoice } from "./pack-import.ts";
import { PackPicker } from "./pack-picker.tsx";

interface ImportDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  profile: RuntimeProfileView;
  submitLabel: string;
  /** What happens to the pack, where the page behind does not say so. */
  effect?: ReactNode;
  /** What it answers keeps the dialog open until then. */
  onPick: (pack: PackChoice) => ReturnType<Press>;
}

/** Picks a modpack for a group; the import itself goes on in the group's templates. */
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
      size="wide"
      submitLabel={submitLabel}
      problems={{
        pack: pack === undefined ? t("templates.import.pickPack") : undefined,
      }}
      disabled={loading}
      onSubmit={() => (pack === undefined ? undefined : onPick(pack))}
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
