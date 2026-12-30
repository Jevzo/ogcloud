import { cn } from "@ogcloud/ui";
import type { ReactNode } from "react";

/** A page's main part and its side panel across the full width, two to one, so previews grow with the screen (D-0235). */
export function PageColumns({
  aside,
  sticky = false,
  children,
}: {
  /** Null leaves the whole width to the main part. */
  aside: ReactNode;
  /** The side panel stays in view below the top bar while a long form scrolls. */
  sticky?: boolean;
  children: ReactNode;
}) {
  const main = <div className="flex min-w-0 flex-col gap-6">{children}</div>;
  if (aside === null) return main;
  return (
    <div className="grid grid-cols-[minmax(0,2fr)_minmax(var(--container-aside-min),1fr)] items-start gap-6">
      {main}
      <div
        className={cn("flex min-w-0 flex-col gap-6", sticky && "sticky top-18")}
      >
        {aside}
      </div>
    </div>
  );
}
