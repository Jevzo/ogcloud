import type { LucideIcon } from "lucide-react";
import { type ReactNode, useId } from "react";

/** One thing of a few in a card, such as a login or a passkey: what it is, a line about it and what can be done. */
export function ItemRow({
  icon: Icon,
  title,
  detail,
  children,
}: {
  icon: LucideIcon;
  /** With its badge beside it, if it has one. */
  title: ReactNode;
  detail: ReactNode;
  /** Its buttons. */
  children?: ReactNode;
}) {
  const titleId = useId();
  return (
    <li className="flex items-center gap-3 border-border-subtle border-t py-2.5 first:border-t-0 first:pt-0">
      <Icon aria-hidden="true" size={18} className="shrink-0 text-text-2" />
      <span className="flex min-w-0 flex-1 flex-col">
        <span
          id={titleId}
          data-skeleton=""
          className="flex items-center gap-2 self-start font-label"
        >
          {title}
        </span>
        <span data-skeleton="" className="self-start text-meta text-text-3">
          {detail}
        </span>
      </span>
      {children == null ? null : (
        // Its buttons read the same in every row, so the row's title is said with them.
        <fieldset aria-labelledby={titleId} className="flex gap-1.5">
          {children}
        </fieldset>
      )}
    </li>
  );
}
