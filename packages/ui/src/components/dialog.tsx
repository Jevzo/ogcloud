import { Dialog as Primitive } from "radix-ui";
import { type ReactNode, useId, useState } from "react";
import { useTranslation } from "react-i18next";
import { cn } from "../lib/cn.ts";
import { Button } from "./button.tsx";
import { Input } from "./input.tsx";

interface DialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: ReactNode;
  description?: ReactNode | undefined;
  children?: ReactNode;
  /** The actions, right-aligned with the primary one last (D-0210). */
  footer: ReactNode;
  className?: string | undefined;
  /** False keeps Escape and clicks outside from closing it, e.g. while it shows something only once. */
  dismissible?: boolean;
}

// Radix closes on Escape and outside clicks unless their events are stopped.
const stay = (event: Event) => event.preventDefault();

export function Dialog({
  open,
  onOpenChange,
  title,
  description,
  children,
  footer,
  className,
  dismissible = true,
}: DialogProps) {
  return (
    <Primitive.Root open={open} onOpenChange={onOpenChange}>
      <Primitive.Portal>
        <Primitive.Overlay className="fixed inset-0 z-40 bg-scrim data-[state=closed]:animate-fade-out data-[state=open]:animate-fade-in" />
        <Primitive.Content
          {...(dismissible
            ? {}
            : { onEscapeKeyDown: stay, onInteractOutside: stay })}
          className={cn(
            "fixed top-1/2 left-1/2 z-50 flex max-h-[calc(100dvh-2rem)] w-[min(30rem,calc(100vw-2rem))] -translate-x-1/2 -translate-y-1/2 flex-col gap-3 rounded-popover border border-border bg-floating p-5 shadow-overlay outline-none data-[state=closed]:animate-dialog-out data-[state=open]:animate-dialog-in",
            className,
          )}
        >
          <Primitive.Title className="text-title">{title}</Primitive.Title>
          {description === undefined ? null : (
            <Primitive.Description className="text-text-2">
              {description}
            </Primitive.Description>
          )}
          {/* Long content scrolls between the title and the actions; the padding keeps focus rings unclipped. */}
          {children == null ? null : (
            <div className="-mx-5 -my-1 flex min-h-0 flex-col gap-3 overflow-y-auto px-5 py-1">
              {children}
            </div>
          )}
          <div className="flex justify-end gap-2 pt-2">{footer}</div>
        </Primitive.Content>
      </Primitive.Portal>
    </Primitive.Root>
  );
}

interface ConfirmDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: ReactNode;
  /** What happens, in the reader's terms. */
  description: ReactNode;
  confirmLabel: string;
  /** Irreversible or network-wide: a danger button, and the target's name must be typed (D-0210). */
  typedName?: string;
  /** What the action still needs to know, above the typed name. */
  children?: ReactNode;
  /** While what `children` asks for is missing or wrong. */
  disabled?: boolean;
  /** Rejects to keep the dialog open, e.g. to try again; reporting why is the action's own job. */
  onConfirm: () => Promise<void> | void;
}

/** Confirms a destructive action; the dialog stays open, busy, until the action has finished. */
export function ConfirmDialog({
  open,
  onOpenChange,
  title,
  description,
  confirmLabel,
  typedName,
  children,
  disabled = false,
  onConfirm,
}: ConfirmDialogProps) {
  const { t } = useTranslation("ui");
  const inputId = useId();
  const [typed, setTyped] = useState("");
  const [busy, setBusy] = useState(false);
  const ready = !disabled && (typedName === undefined || typed === typedName);

  const close = (next: boolean) => {
    if (!next) setTyped("");
    onOpenChange(next);
  };
  const confirm = async () => {
    setBusy(true);
    try {
      await onConfirm();
      close(false);
    } catch (error) {
      console.error("A confirmed action failed; the dialog stays open", error);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Dialog
      open={open}
      onOpenChange={close}
      title={title}
      description={description}
      footer={
        <>
          <Button kind="secondary" onClick={() => close(false)} disabled={busy}>
            {t("actions.cancel")}
          </Button>
          <Button
            kind={typedName === undefined ? "primary" : "danger"}
            onClick={confirm}
            disabled={!ready}
            loading={busy}
          >
            {confirmLabel}
          </Button>
        </>
      }
    >
      {children}
      {typedName === undefined ? null : (
        <div className="flex flex-col gap-1.5 pt-1">
          <label htmlFor={inputId} className="font-label">
            {t("confirm.typeName", { name: typedName })}
          </label>
          <Input
            id={inputId}
            mono
            autoComplete="off"
            spellCheck={false}
            value={typed}
            onChange={(event) => setTyped(event.target.value)}
          />
        </div>
      )}
    </Dialog>
  );
}
