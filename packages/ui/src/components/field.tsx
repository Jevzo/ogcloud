import { CircleAlert } from "lucide-react";
import { type ReactNode, useId } from "react";
import { cn } from "../lib/cn.ts";

/** The ids a control needs to name its label, help and error. */
export interface FieldControl {
  id: string;
  "aria-describedby": string | undefined;
  "aria-invalid": true | undefined;
}

interface FieldProps {
  label: ReactNode;
  hint?: ReactNode;
  error?: ReactNode | undefined;
  className?: string;
  children: (control: FieldControl) => ReactNode;
}

/** What is wrong with a control, read out as it appears. */
export function FieldProblem({
  id,
  children,
}: {
  id?: string;
  children: ReactNode;
}) {
  return (
    <span
      id={id}
      role="alert"
      className="flex items-center gap-1.5 text-danger text-small"
    >
      <CircleAlert aria-hidden="true" size={14} className="shrink-0" />
      {children}
    </span>
  );
}

/** A label, the control, then its error and its help text, which says how to put it right; wired for screen readers. */
export function Field({ label, hint, error, className, children }: FieldProps) {
  const id = useId();
  const errorId = `${id}-error`;
  const hintId = `${id}-hint`;
  // An error that only repeats the help stands in its place.
  const help = hint === error ? undefined : hint;
  const describedBy = [
    error === undefined ? [] : errorId,
    help === undefined ? [] : hintId,
  ].flat();
  return (
    <div className={cn("flex flex-col gap-1.5", className)}>
      <label htmlFor={id} className="font-label text-body">
        {label}
      </label>
      {children({
        id,
        "aria-describedby":
          describedBy.length === 0 ? undefined : describedBy.join(" "),
        "aria-invalid": error === undefined ? undefined : true,
      })}
      {error === undefined ? null : (
        <FieldProblem id={errorId}>{error}</FieldProblem>
      )}
      {help === undefined ? null : (
        <span id={hintId} className="text-small text-text-3">
          {help}
        </span>
      )}
    </div>
  );
}
