import { ActionDialog, CheckedField, Input, useOnOpen } from "@ogcloud/ui";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { app, type Network } from "./app.ts";
import { NameField } from "./name-field.tsx";
import { kindOf, refusalOf } from "./refusal.ts";

interface AddNetworkDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  onAdded: (network: Network) => void;
}

/** Adds a network by its dashboard's address, once an OgCloud answers there. */
export function AddNetworkDialog({
  open,
  onOpenChange,
  onAdded,
}: AddNetworkDialogProps) {
  const { t } = useTranslation("desktop");
  const [address, setAddress] = useState("");
  const [name, setName] = useState("");
  const [busy, setBusy] = useState(false);
  const [refused, setRefused] = useState<{ error: unknown }>();
  useOnOpen(open, () => {
    setAddress("");
    setName("");
    setRefused(undefined);
  });
  const submit = () => {
    setBusy(true);
    setRefused(undefined);
    app
      .addNetwork(address, name)
      .then(
        (network) => {
          onOpenChange(false);
          onAdded(network);
        },
        (error: unknown) => setRefused({ error }),
      )
      .finally(() => setBusy(false));
  };
  const reason = refused && refusalOf(refused.error, t);
  const aboutName = refused && kindOf(refused.error) === "nameTooLong";
  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("networks.add.title")}
      submitLabel={t("networks.add.action")}
      onSubmit={submit}
      problems={{
        address: address.trim() === "" ? t("refusals.noAddress") : undefined,
      }}
      busy={busy}
    >
      <CheckedField
        name="address"
        label={t("networks.add.address")}
        hint={t("networks.add.addressHint")}
        error={aboutName ? undefined : reason}
      >
        {(control) => (
          <Input
            {...control}
            mono
            inputMode="url"
            autoCapitalize="none"
            autoComplete="off"
            spellCheck={false}
            value={address}
            placeholder="cloud.example.com"
            onChange={(event) => setAddress(event.target.value)}
          />
        )}
      </CheckedField>
      <NameField
        value={name}
        onChange={setName}
        hint={t("networks.add.nameHint")}
        problem={aboutName ? reason : undefined}
      />
    </ActionDialog>
  );
}
