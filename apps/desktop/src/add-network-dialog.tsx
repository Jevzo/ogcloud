import { ActionDialog, CheckedField, Input, useOnOpen } from "@ogcloud/ui";
import { useRef, useState } from "react";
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
  const [refused, setRefused] = useState<{ error: unknown }>();
  const attempt = useRef<AbortController>(null);
  useOnOpen(open, () => {
    setAddress("");
    setName("");
    setRefused(undefined);
  });
  const changeOpen = (open: boolean) => {
    // Whatever address is being checked, nobody wants it any more.
    attempt.current?.abort();
    onOpenChange(open);
  };
  const add = async (signal: AbortSignal) => {
    try {
      await app.checkAddress(address);
      if (signal.aborted) return false;
      onAdded(await app.addNetwork(address, name));
      return true;
    } catch (error) {
      if (!signal.aborted) setRefused({ error });
      return false;
    }
  };
  const submit = () => {
    setRefused(undefined);
    const mine = new AbortController();
    attempt.current = mine;
    const givenUp = new Promise<false>((resolve) =>
      mine.signal.addEventListener("abort", () => resolve(false)),
    );
    return Promise.race([givenUp, add(mine.signal)]);
  };
  const reason = refused && refusalOf(refused.error, t);
  const aboutName = refused && kindOf(refused.error) === "nameTooLong";
  return (
    <ActionDialog
      open={open}
      onOpenChange={changeOpen}
      title={t("networks.add.title")}
      submitLabel={t("networks.add.action")}
      onSubmit={submit}
      interruptible
      problems={{
        address: address.trim() === "" ? t("refusals.noAddress") : undefined,
      }}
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
