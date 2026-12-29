import type { ComponentProps } from "react";
import { cn } from "../lib/cn.ts";
import { controlFrame } from "./input.tsx";

interface TextareaProps extends ComponentProps<"textarea"> {
  mono?: boolean;
}

/** Plain text of several lines, which grows with what is written in it; in-game texts have the TagTextField. */
export function Textarea({ mono = false, className, ...props }: TextareaProps) {
  return (
    <span
      data-skeleton=""
      className={cn(controlFrame, "flex overflow-hidden", className)}
    >
      <textarea
        {...props}
        className={cn(
          "field-sizing-content max-h-60 min-h-14 w-full resize-none bg-transparent px-2.5 py-2 outline-none placeholder:text-text-3 disabled:text-text-disabled",
          mono ? "font-mono text-mono" : "text-body",
        )}
      />
    </span>
  );
}
