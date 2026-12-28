import { Card, cn, Input } from "@ogcloud/ui";
import type { ReactNode } from "react";
import { LoadMore, type Paged } from "./load-more.tsx";

/** A page that is one long list: it ends with the window, so the table in its [ListCard] scrolls and the page does not. */
export function ListPage({
  fills = true,
  children,
}: {
  /** Off while the page shows something other than its list, such as another tab. */
  fills?: boolean;
  children: ReactNode;
}) {
  return (
    <div className={cn("flex flex-col gap-6", fills && "max-h-page")}>
      {children}
    </div>
  );
}

/** The search beside a list's other filters. */
export function SearchFilter({
  label,
  value,
  onChange,
}: {
  label: string;
  value: string;
  onChange: (value: string) => void;
}) {
  return (
    <Input
      className="w-64"
      type="search"
      aria-label={label}
      placeholder={label}
      value={value}
      onChange={(event) => onChange(event.target.value)}
    />
  );
}

/** The card around a [ListPage]'s table (`fills`) and what follows it; as tall as its rows, up to what the page has left. */
export function ListCard({
  paged,
  children,
}: {
  /** A list that comes in pages, whose next one the card offers. */
  paged?: Paged;
  children: ReactNode;
}) {
  return (
    <Card flush className="flex min-h-0 flex-col">
      {children}
      {paged === undefined ? null : <LoadMore paged={paged} />}
    </Card>
  );
}
