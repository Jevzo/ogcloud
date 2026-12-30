import { Dialog as Primitive } from "radix-ui";
import {
  type FormEvent,
  type ReactNode,
  type SyntheticEvent,
  useId,
  useRef,
  useState,
} from "react";
import { useTranslation } from "react-i18next";
import { cn } from "../lib/cn.ts";
import { type Press, usePending } from "../lib/pending.ts";
import { useReturnFocus } from "../lib/return-focus.ts";
import { Button } from "./button.tsx";
import { Input } from "./input.tsx";
import { overlayLook } from "./popover.tsx";

const WIDTHS = {
  regular: "w-dialog",
  wide: "w-dialog-wide",
  picture: "w-dialog-picture",
} as const;

interface DialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: ReactNode;
  description?: ReactNode | undefined;
  children?: ReactNode;
  /** The actions, right-aligned with the primary one last (D-0210). */
  footer: ReactNode;
  /** Wide for one that holds a list to pick from, wider still for one that shows a picture. */
  size?: keyof typeof WIDTHS;
  /** False keeps Escape and clicks outside from closing it: while it shows something only once, or something is sent. */
  dismissible?: boolean;
  /**
   * Makes the dialog a form, which the footer's submit button and Enter in a field send. Once something in it was
   * changed, a click beside it no longer closes it.
   */
  onSubmit?: (() => void) | undefined;
}

// Radix closes on Escape and outside clicks unless their events are stopped.
const stay = (event: Event) => event.preventDefault();

const CONTROLS = "a, button, input:not([type=file]), textarea";

/** Starts in the first field rather than on a text's formatting buttons, and never on Cancel while a field still loads. */
function focusFirstField(event: Event, fields: HTMLElement | null) {
  const controls = [
    ...(fields?.querySelectorAll<HTMLElement>(CONTROLS) ?? []),
  ].filter((control) => control.closest("[role=toolbar]") === null);
  // A question without fields starts on Cancel, as Radix does by itself.
  if (controls.length === 0) return;
  event.preventDefault();
  const first =
    controls.find(
      (control) => !control.matches(":disabled") && control.tabIndex >= 0,
    ) ??
    // Segments are reached through their group, which hands the focus on to the chosen one.
    fields?.querySelector('[role][tabindex="0"]') ??
    event.currentTarget;
  if (first instanceof HTMLElement) first.focus();
  if (first instanceof HTMLInputElement) first.select();
}

export function Dialog({
  open,
  onOpenChange,
  title,
  description,
  children,
  footer,
  size = "regular",
  dismissible = true,
  onSubmit,
}: DialogProps) {
  const returnFocus = useReturnFocus(open);
  const fields = useRef<HTMLDivElement>(null);
  const changed = useRef(false);
  const remember = ({ target }: SyntheticEvent) => {
    if (target instanceof Element && target.closest(CONTROLS) !== null)
      changed.current = true;
  };
  const content = (
    <>
      {/* Long content scrolls between the title and the actions; the padding keeps focus rings unclipped. */}
      {children == null ? null : (
        <div
          ref={fields}
          onInputCapture={remember}
          onClickCapture={remember}
          className="-mx-5 -my-1 flex min-h-0 flex-col gap-3 overflow-y-auto px-5 py-1"
        >
          {children}
        </div>
      )}
      <div className="flex justify-end gap-2 pt-2">{footer}</div>
    </>
  );
  // React passes events on to the component around the dialog, whose own form must not be sent too.
  const submit = (event: FormEvent) => {
    event.preventDefault();
    event.stopPropagation();
    onSubmit?.();
  };
  return (
    <Primitive.Root open={open} onOpenChange={onOpenChange}>
      <Primitive.Portal>
        <Primitive.Overlay className={overlayLook} />
        <Primitive.Content
          onOpenAutoFocus={(event) => {
            changed.current = false;
            focusFirstField(event, fields.current);
          }}
          onCloseAutoFocus={returnFocus}
          onEscapeKeyDown={dismissible ? undefined : stay}
          onInteractOutside={(event) => {
            if (!dismissible || (onSubmit !== undefined && changed.current))
              stay(event);
          }}
          className={cn(
            "fixed top-1/2 left-1/2 z-50 flex max-h-[calc(100dvh-(--spacing(8)))] max-w-[calc(100vw-(--spacing(8)))] -translate-x-1/2 -translate-y-1/2 flex-col gap-3 rounded-popover border border-border bg-floating p-5 shadow-overlay outline-none data-[state=closed]:animate-dialog-out data-[state=open]:animate-dialog-in",
            WIDTHS[size],
          )}
        >
          <Primitive.Title className="text-title">{title}</Primitive.Title>
          {description === undefined ? null : (
            <Primitive.Description className="text-text-2">
              {description}
            </Primitive.Description>
          )}
          {onSubmit === undefined ? (
            content
          ) : (
            <form noValidate onSubmit={submit} className="contents">
              {content}
            </form>
          )}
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
  /** Destructive though it can be undone, such as stopping a server: the button turns red (D-0332). */
  danger?: boolean;
  /** Irreversible or network-wide: a danger button, and the target's name must be typed (D-0210). */
  typedName?: string;
  /** What the action still needs to know, above the typed name. */
  children?: ReactNode;
  /** While what `children` asks for is missing or wrong. */
  disabled?: boolean;
  /** Answers false, or rejects, to keep the dialog open to try again; reporting why is the action's own job. */
  onConfirm: Press;
}

/** Runs a dialog's action: nothing closes the dialog meanwhile, and only what worked closes it afterwards. */
export function useSending(
  action: Press,
  close: () => void,
): { sending: boolean; send: () => void } {
  const { busy, run } = usePending();
  const send = () =>
    run(() => {
      const answer = action();
      if (!(answer instanceof Promise)) {
        close();
        return;
      }
      return answer.then(
        (worked) => (worked === false ? undefined : close()),
        (error: unknown) =>
          console.error("A dialog's action failed; it stays open", error),
      );
    });
  return { sending: busy, send };
}

/** The last step before something that cannot be undone or reaches the whole network: its name, typed (D-0210). */
export function TypedName({
  name,
  value,
  onChange,
}: {
  name: string;
  value: string;
  onChange: (value: string) => void;
}) {
  const { t } = useTranslation("ui");
  const id = useId();
  return (
    <div className="flex flex-col gap-1.5 pt-1">
      <label htmlFor={id} className="font-label">
        {t("confirm.typeName", { name })}
      </label>
      <Input
        id={id}
        mono
        autoComplete="off"
        spellCheck={false}
        value={value}
        onChange={(event) => onChange(event.target.value)}
      />
    </div>
  );
}

/** Confirms an action; the dialog stays open, busy, until the action has finished. */
export function ConfirmDialog({
  open,
  onOpenChange,
  title,
  description,
  confirmLabel,
  danger = false,
  typedName,
  children,
  disabled = false,
  onConfirm,
}: ConfirmDialogProps) {
  const { t } = useTranslation("ui");
  const [typed, setTyped] = useState("");
  const ready = !disabled && (typedName === undefined || typed === typedName);

  const close = (next: boolean) => {
    if (!next) setTyped("");
    onOpenChange(next);
  };
  const { sending, send } = useSending(onConfirm, () => close(false));

  return (
    <Dialog
      open={open}
      onOpenChange={close}
      title={title}
      description={description}
      dismissible={!sending}
      onSubmit={() => (ready ? send() : undefined)}
      footer={
        <>
          <Button
            kind="secondary"
            onClick={() => close(false)}
            disabled={sending}
          >
            {t("actions.cancel")}
          </Button>
          <Button
            kind={danger || typedName !== undefined ? "danger" : "primary"}
            type="submit"
            disabled={!ready}
            loading={sending}
          >
            {confirmLabel}
          </Button>
        </>
      }
    >
      {children}
      {typedName === undefined ? null : (
        <TypedName name={typedName} value={typed} onChange={setTyped} />
      )}
    </Dialog>
  );
}
