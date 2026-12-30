import { ConfirmDialog, Field, Input, Note, useOnOpen } from "@ogcloud/ui";
import { Construction } from "lucide-react";
import { type ComponentProps, useState } from "react";
import { useTranslation } from "react-i18next";

// Only a starting point, like a new group's settings: the number shown is the number sent.
const USUAL_BATCH = "5";
const BATCH = /^\d{0,4}$/;

interface RollDialogProps
  extends Omit<
    ComponentProps<typeof ConfirmDialog>,
    "children" | "disabled" | "onConfirm"
  > {
  /** Set for a restart while maintenance, which it needs, is off: it starts first, and this says what that does. */
  maintenance?: string | undefined;
  /** Set where there is only one server to replace, so there are no batches to ask about. */
  single?: boolean;
  /** Answers false to keep the dialog open, as ConfirmDialog's. */
  onConfirm: (batchSize: number) => Promise<boolean>;
}

/** Confirms a job that replaces servers batch by batch, and asks how many go at a time where there are several. */
export function RollDialog({
  open,
  confirmLabel,
  maintenance,
  single = false,
  onConfirm,
  ...dialog
}: RollDialogProps) {
  const { t } = useTranslation("web");
  const [batch, setBatch] = useState(USUAL_BATCH);
  useOnOpen(open, () => setBatch(USUAL_BATCH));
  const batchSize = Number(batch);

  return (
    <ConfirmDialog
      {...dialog}
      open={open}
      confirmLabel={
        maintenance === undefined ? confirmLabel : t("roll.maintenance.submit")
      }
      disabled={batchSize < 1}
      onConfirm={() => onConfirm(batchSize)}
    >
      {maintenance === undefined ? null : (
        <Note tone="warning" icon={Construction}>
          <div className="font-label">{t("roll.maintenance.title")}</div>
          <div className="text-small text-text-2">
            {maintenance} {t("roll.maintenance.stays")}
          </div>
        </Note>
      )}
      {single ? null : (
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
                if (BATCH.test(event.target.value))
                  setBatch(event.target.value);
              }}
            />
          )}
        </Field>
      )}
    </ConfirmDialog>
  );
}
