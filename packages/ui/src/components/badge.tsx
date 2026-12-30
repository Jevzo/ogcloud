import type { LucideIcon } from "lucide-react";
import type { ReactNode } from "react";
import { cn } from "../lib/cn.ts";

export type Tone =
  | "neutral"
  /** Honey: marks the one item that stands apart, such as the default group or the viewer's own row (D-0231). */
  | "highlight"
  | "success"
  | "warning"
  | "danger"
  | "info";

/** A tone's ink on its tint, for badges and for icons in a circle. */
export const toneSoft: Record<Tone, string> = {
  neutral: "bg-surface-3 text-text-2",
  highlight: "bg-honey text-on-honey",
  success: "bg-success-soft text-success",
  warning: "bg-warning-soft text-warning",
  danger: "bg-danger-soft text-danger",
  info: "bg-info-soft text-info",
};

interface BadgeProps {
  tone: Tone;
  /** States never rely on colour alone: a badge carries an icon, or a dot when no icon fits. */
  icon?: LucideIcon;
  children: ReactNode;
  className?: string;
}

export function Badge({ tone, icon: Icon, children, className }: BadgeProps) {
  return (
    <span
      data-skeleton=""
      className={cn(
        "inline-flex h-5.5 shrink-0 items-center gap-1.5 whitespace-nowrap rounded-full px-2 font-label text-meta",
        toneSoft[tone],
        className,
      )}
    >
      {Icon ? (
        <Icon aria-hidden="true" size={13} strokeWidth={2} />
      ) : (
        <span aria-hidden="true" className="size-1.5 rounded-full bg-current" />
      )}
      {children}
    </span>
  );
}
