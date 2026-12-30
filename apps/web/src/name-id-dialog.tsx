import { ActionDialog, CheckedField, Input, useOnOpen } from "@ogcloud/ui";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "./errors.ts";

interface NameIdDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  description: string;
  submitLabel: string;
  name: { label: string; placeholder: string };
  /** `schema` is the contract's rule for the id, as orval generates it (D-0011). */
  id: {
    label: string;
    hint: string;
    placeholder: string;
    schema: { safeParse: (value: string) => { success: boolean } };
  };
  create: (id: string, name: string) => Promise<unknown>;
  /** The toast once it exists. */
  done: (name: string) => string;
  /** Usually opens the new thing's page, where the rest is set. */
  onCreated: (id: string) => void;
}

/** Creates something that needs only a name and a fixed id; the rest is set on its page (D-0210). */
export function NameIdDialog({
  open,
  onOpenChange,
  title,
  description,
  submitLabel,
  name: nameField,
  id: idField,
  create,
  done,
  onCreated,
}: NameIdDialogProps) {
  const { t } = useTranslation("web");
  const send = useSend(
    (sent: { id: string; name: string }) => create(sent.id, sent.name),
    {
      done: (_, sent) => done(sent.name),
      onDone: (_, sent) => onCreated(sent.id),
    },
  );
  const [id, setId] = useState("");
  const [name, setName] = useState("");
  useOnOpen(open, () => {
    setId("");
    setName("");
  });
  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={title}
      description={description}
      submitLabel={submitLabel}
      onSubmit={() => send({ id, name: name.trim() })}
      problems={{
        name: name.trim() === "" ? t("forms.required") : undefined,
        id:
          id === ""
            ? t("forms.required")
            : idField.schema.safeParse(id).success
              ? undefined
              : t("forms.invalid"),
      }}
    >
      <CheckedField name="name" label={nameField.label}>
        {(control) => (
          <Input
            {...control}
            value={name}
            placeholder={nameField.placeholder}
            onChange={(event) => setName(event.target.value)}
          />
        )}
      </CheckedField>
      <CheckedField name="id" label={idField.label} hint={idField.hint}>
        {(control) => (
          <Input
            {...control}
            mono
            value={id}
            placeholder={idField.placeholder}
            onChange={(event) => setId(event.target.value)}
          />
        )}
      </CheckedField>
    </ActionDialog>
  );
}
