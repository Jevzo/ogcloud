import { Card, cn } from "@ogcloud/ui";
import type { ReactNode } from "react";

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

/** The card around a [ListPage]'s table (`fills`) and what follows it; as tall as its rows, up to what the page has left. */
export function ListCard({ children }: { children: ReactNode }) {
  return (
    <Card
      flush
      className="flex min-h-0 flex-col pb-0 [&_tbody>tr:last-child>td]:border-b-0"
    >
      {children}
    </Card>
  );
}
