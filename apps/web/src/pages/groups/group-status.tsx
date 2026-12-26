import type { GroupOverview } from "@ogcloud/api-client";
import { Badge, type Tone } from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import {
  CircleCheck,
  CircleDashed,
  Construction,
  type LucideIcon,
  OctagonPause,
} from "lucide-react";
import { useTranslation } from "react-i18next";
import { RECORD_LINK } from "../../columns.tsx";
import { useCanOpen } from "../../permissions.ts";

/** A group's states, most urgent first. */
export const GROUP_STATUSES = [
  "paused",
  "maintenance",
  "online",
  "idle",
] as const;
export type GroupStatus = (typeof GROUP_STATUSES)[number];

export const STATUS_LOOK: Record<
  GroupStatus,
  { tone: Exclude<Tone, "highlight">; icon: LucideIcon }
> = {
  paused: { tone: "danger", icon: OctagonPause },
  maintenance: { tone: "warning", icon: Construction },
  online: { tone: "success", icon: CircleCheck },
  idle: { tone: "neutral", icon: CircleDashed },
};

export function statusOf(group: GroupOverview): GroupStatus {
  if (group.crashLoopPaused) return "paused";
  if (group.maintenance) return "maintenance";
  return group.running > 0 ? "online" : "idle";
}

/** A group's state at a glance: paused starts first, then maintenance, then whether it runs anything. */
export function GroupStatusBadge({ group }: { group: GroupOverview }) {
  const { t } = useTranslation("web");
  const status = statusOf(group);
  return <Badge {...STATUS_LOOK[status]}>{t(`groups.status.${status}`)}</Badge>;
}

/** A group's name, which leads to its page for those who may open it. */
export function GroupLink({ id }: { id: string }) {
  if (!useCanOpen("/groups")) return <span className="font-label">{id}</span>;
  return (
    <Link
      to="/groups/$groupId"
      params={{ groupId: id }}
      className={RECORD_LINK}
    >
      {id}
    </Link>
  );
}
