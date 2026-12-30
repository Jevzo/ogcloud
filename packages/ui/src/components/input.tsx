import { type ComponentProps, type ReactNode, useId } from "react";
import { cn } from "../lib/cn.ts";

/** The outline and focus every text control shares, invalid ones in the danger colour. */
export const controlFrame =
  "rounded-control border border-border-control bg-surface text-text focus-within:border-accent focus-within:ring-3 focus-within:ring-accent/30 aria-invalid:border-danger aria-invalid:ring-3 aria-invalid:ring-danger-soft has-[[aria-invalid=true]]:border-danger has-[[aria-invalid=true]]:ring-3 has-[[aria-invalid=true]]:ring-danger-soft";

/** A button that opens a picker and shows what is picked: a select, a combobox, a date. */
export const controlTrigger = cn(
  controlFrame,
  "flex h-control w-full cursor-pointer items-center gap-2 px-2.5 text-left outline-none focus-visible:border-accent focus-visible:ring-3 focus-visible:ring-accent/30 disabled:cursor-not-allowed disabled:opacity-45 aria-expanded:border-accent aria-expanded:ring-3 aria-expanded:ring-accent/30",
);

interface InputProps extends ComponentProps<"input"> {
  /** A unit or short text after the value, e.g. MiB. */
  suffix?: ReactNode;
  mono?: boolean;
}

export function Input({
  suffix,
  mono = false,
  className,
  ...props
}: InputProps) {
  const suffixId = useId();
  const describedBy = [
    suffix === undefined ? undefined : suffixId,
    props["aria-describedby"],
  ].filter((id) => id !== undefined);
  return (
    <span
      data-skeleton=""
      className={cn(
        controlFrame,
        "flex h-control items-center overflow-hidden",
        className,
      )}
    >
      <input
        {...props}
        aria-describedby={
          describedBy.length === 0 ? undefined : describedBy.join(" ")
        }
        className={cn(
          "h-full min-w-0 flex-1 bg-transparent px-2.5 outline-none placeholder:text-text-3 disabled:text-text-disabled",
          mono ? "font-mono text-mono" : "text-body",
        )}
      />
      {suffix === undefined ? null : (
        <span
          id={suffixId}
          className="grid h-full place-items-center border-border border-l px-2.5 text-small text-text-3"
        >
          {suffix}
        </span>
      )}
    </span>
  );
}
