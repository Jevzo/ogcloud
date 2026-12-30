import type { ComponentProps } from "react";
import { cn } from "../lib/cn.ts";
import { controlFrame } from "./input.tsx";

/** Plain text of several lines, which grows with what is written in it; in-game texts have the TagTextField. */
export function Textarea({ className, ...props }: ComponentProps<"textarea">) {
  return (
    <span
      data-skeleton=""
      className={cn(controlFrame, "flex overflow-hidden", className)}
    >
      <textarea
        {...props}
        className="field-sizing-content max-h-60 min-h-14 w-full resize-none bg-transparent px-2.5 py-2 text-body outline-none placeholder:text-text-3 disabled:text-text-disabled"
      />
    </span>
  );
}
