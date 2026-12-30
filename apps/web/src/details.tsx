import { cn, Value } from "@ogcloud/ui";
import type { ReactNode } from "react";
import { NO_VALUE } from "./format.ts";

/** Labelled facts about one thing, label beside value. */
export function Details({ children }: { children: ReactNode }) {
  return (
    <dl className="grid grid-cols-[max-content_minmax(0,1fr)] items-baseline gap-x-8 gap-y-3">
      {children}
    </dl>
  );
}

export function DetailRow({
  label,
  children,
}: {
  label: string;
  children: ReactNode;
}) {
  return (
    <>
      <dt className="text-text-3">{label}</dt>
      <dd className="m-0">
        <Value>{children}</Value>
      </dd>
    </>
  );
}

/** An id, an address or another text of machines, in the mono face. */
export function Mono({
  className,
  children,
}: {
  className?: string;
  children: ReactNode;
}) {
  return (
    <span className={cn("font-mono text-mono", className)}>{children}</span>
  );
}

/** Stands where a value would, for one that there is not or that nobody knows. */
export function Unknown() {
  return <span className="text-text-2">{NO_VALUE}</span>;
}
