import type { GroupOverview } from "@ogcloud/api-client";
import { Badge, type Tone } from "@ogcloud/ui";
import {
  CircleCheck,
  CircleDashed,
  Construction,
  type LucideIcon,
  OctagonPause,
  SaveOff,
} from "lucide-react";
import { useTranslation } from "react-i18next";
import { GroupLink } from "../../links.tsx";
import { DefaultBadge } from "../permissions/rank-look.tsx";
import { useDefaultGroupId } from "./group-ids.ts";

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

/** The state, and beside it that the last server stopped without saving, which nothing else in a list would tell. */
export function GroupStatusBadges({ group }: { group: GroupOverview }) {
  const { t } = useTranslation("web");
  return (
    <span className="inline-flex items-center gap-1.5">
      <GroupStatusBadge group={group} />
      {group.saveFailed ? (
        <Badge tone="warning" icon={SaveOff}>
          {t("groups.status.unsaved")}
        </Badge>
      ) : null}
    </span>
  );
}

/** Marks the group where players land, whose maintenance keeps everybody off the network. */
export function DefaultGroupBadge({ id }: { id: string }) {
  return useDefaultGroupId() === id ? <DefaultBadge /> : null;
}

/** A group in its list's first column. */
export function GroupName({ id }: { id: string }) {
  return (
    <span className="flex items-center gap-2">
      <GroupLink own id={id} />
      <DefaultGroupBadge id={id} />
    </span>
  );
}
