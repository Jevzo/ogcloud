import { Badge } from "@ogcloud/ui";
import { CircleCheck, CircleDashed } from "lucide-react";
import type { ReactNode } from "react";

/** Whether something is on, in the words of what it is: a rule, an account, a player. */
export function OnOffBadge({
  on,
  children,
}: {
  on: boolean;
  children: ReactNode;
}) {
  return (
    <Badge
      tone={on ? "success" : "neutral"}
      icon={on ? CircleCheck : CircleDashed}
    >
      {children}
    </Badge>
  );
}
