import { motion } from "motion/react";
import type { ComponentProps } from "react";
import { cn } from "../lib/cn.ts";

/** A page's main actions at its foot, in view however long the page is (D-0210); it moves only where told to. */
export function ActionBar({
  className,
  ...props
}: ComponentProps<typeof motion.div>) {
  return (
    <motion.div
      {...props}
      data-pinned=""
      className={cn(
        "sticky bottom-4 z-30 flex h-14 items-center justify-end gap-2 rounded-popover border border-border bg-floating px-3 shadow-popover",
        className,
      )}
    />
  );
}
