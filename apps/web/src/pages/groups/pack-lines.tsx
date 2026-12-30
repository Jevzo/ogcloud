import { Value } from "@ogcloud/ui";
import { Package } from "lucide-react";
import type { ReactNode } from "react";

interface PackLinesProps {
  title: string;
  description?: string;
}

/** A modpack's icon and name, with what it is about below where somebody picks one. */
export function PackLines({ title, description }: PackLinesProps) {
  return (
    <>
      <Package
        aria-hidden="true"
        size={16}
        strokeWidth={1.75}
        className="shrink-0 text-text-3"
      />
      <span className="flex min-w-0 flex-1 flex-col">
        <Value className="truncate font-label">{title}</Value>
        {description === undefined ? null : (
          <Value className="truncate text-meta text-text-3">
            {description}
          </Value>
        )}
      </span>
    </>
  );
}

/** The modpack somebody chose, with the buttons that change it. */
export function ChosenPack({
  children,
  ...pack
}: PackLinesProps & { children: ReactNode }) {
  return (
    <div className="flex w-full items-center gap-3 rounded-control border border-border bg-surface-2 py-2 pr-2 pl-3">
      <PackLines {...pack} />
      {children}
    </div>
  );
}
