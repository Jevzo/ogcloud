import { utilityNames } from "@ogcloud/tokens";
import { type ClassValue, clsx } from "clsx";
import { extendTailwindMerge } from "tailwind-merge";

// tailwind-merge must know OgCloud's token names, or it reads `text-kpi` as a colour and drops one of
// `text-kpi text-text-2`.
const merge = extendTailwindMerge({
  override: {
    theme: {
      color: [...utilityNames.colour],
      text: [...utilityNames.text],
      radius: [...utilityNames.radius],
      shadow: [...utilityNames.shadow],
      "font-weight": [...utilityNames.fontWeight],
      font: [...utilityNames.font],
      ease: [...utilityNames.ease],
      container: [...utilityNames.container],
    },
  },
  extend: {
    theme: {
      spacing: [...utilityNames.spacing],
    },
  },
});

/** Joins class names, letting later utilities win over earlier ones of the same kind. */
export function cn(...classes: ClassValue[]): string {
  return merge(clsx(classes));
}
