import { ActionDialog, useOnOpen } from "@ogcloud/ui";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { app, type Network } from "./app.ts";
import { NameField } from "./name-field.tsx";
import { refusalOf } from "./refusal.ts";

interface RenameNetworkDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  network: Network;
  onRenamed: () => void;
}

export function RenameNetworkDialog({
  open,
  onOpenChange,
  network,
  onRenamed,
}: RenameNetworkDialogProps) {
  const { t } = useTranslation("desktop");
  const [name, setName] = useState(network.name);
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<string>();
  useOnOpen(open, () => {
    setName(network.name);
    setProblem(undefined);
  });
  const submit = () => {
    setBusy(true);
    setProblem(undefined);
    app
      .renameNetwork(network.id, name)
      .then(
        () => {
          onOpenChange(false);
          onRenamed();
        },
        (error: unknown) => setProblem(refusalOf(error, t)),
      )
      .finally(() => setBusy(false));
  };
  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("networks.rename.title", { name: network.name })}
      submitLabel={t("networks.rename.action")}
      onSubmit={submit}
      busy={busy}
    >
      <NameField
        value={name}
        onChange={setName}
        hint={t("networks.rename.hint")}
        problem={problem}
      />
    </ActionDialog>
  );
}
