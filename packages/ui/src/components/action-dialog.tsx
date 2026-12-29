import { type ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";
import { Button } from "./button.tsx";
import { CheckedFields, type Problems, useCheck } from "./check.tsx";
import { Dialog } from "./dialog.tsx";

interface ActionDialogProps {
  open: boolean;
  /** Also what Cancel calls, with false. */
  onOpenChange: (open: boolean) => void;
  title: string;
  description?: ReactNode;
  /** For a dialog that holds a list to pick from. */
  size?: "regular" | "wide";
  submitLabel: string;
  onSubmit: () => void;
  /** What keeps it from acting, by CheckedField's name: pressing the button marks those fields. */
  problems?: Problems;
  /** Only while something it needs still loads, or a name must be typed; anything else is a problem. */
  disabled?: boolean;
  busy: boolean;
  kind?: "primary" | "danger";
  children: ReactNode;
}

/** A dialog that takes some input and then acts: Cancel, then the action itself, last (D-0210). */
export function ActionDialog({
  open,
  onOpenChange,
  title,
  description,
  size = "regular",
  submitLabel,
  onSubmit,
  problems = {},
  disabled = false,
  busy,
  kind = "primary",
  children,
}: ActionDialogProps) {
  const { t } = useTranslation("ui");
  const check = useCheck(problems, onSubmit);
  useOnOpen(open, check.reset);
  return (
    <Dialog
      open={open}
      onOpenChange={onOpenChange}
      title={title}
      description={description}
      size={size}
      onSubmit={check.submit}
      footer={
        <>
          <Button kind="secondary" onClick={() => onOpenChange(false)}>
            {t("actions.cancel")}
          </Button>
          <Button kind={kind} type="submit" disabled={disabled} loading={busy}>
            {submitLabel}
          </Button>
        </>
      }
    >
      <CheckedFields check={check}>{children}</CheckedFields>
    </Dialog>
  );
}

/**
 * Runs `reset` as a dialog opens, so it never shows what was typed before a cancel; resetting on open rather than on
 * close keeps the content in place while the dialog animates out.
 */
export function useOnOpen(open: boolean, reset: () => void): void {
  const [wasOpen, setWasOpen] = useState(open);
  if (open !== wasOpen) {
    setWasOpen(open);
    if (open) reset();
  }
}
