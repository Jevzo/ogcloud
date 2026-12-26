import { ConfirmDialog, Field, Input } from "@ogcloud/ui";
import { type ComponentProps, useState } from "react";
import { useTranslation } from "react-i18next";
import { useOnOpen } from "./action-dialog.tsx";

// Only a starting point, like a new group's settings: the number shown is the number sent.
const USUAL_BATCH = "5";
const BATCH = /^\d{0,4}$/;

interface RollDialogProps
  extends Omit<
    ComponentProps<typeof ConfirmDialog>,
    "children" | "disabled" | "onConfirm"
  > {
  /** Rejects to keep the dialog open, as ConfirmDialog's. */
  onConfirm: (batchSize: number) => Promise<void>;
}

/** Confirms a job that replaces servers batch by batch, and asks how many go at a time. */
export function RollDialog({ open, onConfirm, ...dialog }: RollDialogProps) {
  const { t } = useTranslation("web");
  const [batch, setBatch] = useState(USUAL_BATCH);
  useOnOpen(open, () => setBatch(USUAL_BATCH));
  const batchSize = Number(batch);

  return (
    <ConfirmDialog
      {...dialog}
      open={open}
      disabled={batchSize < 1}
      onConfirm={() => onConfirm(batchSize)}
    >
      <Field
        label={t("roll.batch")}
        hint={t("roll.batchHint")}
        error={batchSize < 1 ? t("forms.atLeast", { limit: "1" }) : undefined}
      >
        {(control) => (
          <Input
            {...control}
            inputMode="numeric"
            autoComplete="off"
            value={batch}
            onChange={(event) => {
              if (BATCH.test(event.target.value)) setBatch(event.target.value);
            }}
          />
        )}
      </Field>
    </ConfirmDialog>
  );
}
