import { cn, type Tone, toneSoft } from "@ogcloud/ui";
import type { LucideIcon } from "lucide-react";

/** An icon in a circle of its tone's tint, beside what it stands for. */
export function IconDisc({
  icon: Icon,
  tone = "neutral",
  size = "md",
}: {
  icon: LucideIcon;
  tone?: Tone;
  /** Small in a list of events, where the text is the news. */
  size?: "sm" | "md";
}) {
  const small = size === "sm";
  return (
    <span
      aria-hidden="true"
      data-skeleton=""
      className={cn(
        "grid shrink-0 place-items-center rounded-full",
        small ? "size-7" : "size-8",
        toneSoft[tone],
      )}
    >
      <Icon size={small ? 14 : 16} strokeWidth={small ? 2 : 1.75} />
    </span>
  );
}
