import type { ScalingLogView } from "@ogcloud/api-client";
import type { Tone } from "@ogcloud/ui";
import {
  ArrowDownToLine,
  type LucideIcon,
  Play,
  RotateCcw,
  Square,
} from "lucide-react";
import { useTranslation } from "react-i18next";
import { ActivityLink, EventItem, EventsCard } from "../../event-item.tsx";

const ACTION_LOOK: Record<
  ScalingLogView["action"],
  { icon: LucideIcon; tone: Tone }
> = {
  START: { icon: Play, tone: "success" },
  DRAIN: { icon: ArrowDownToLine, tone: "warning" },
  UNDRAIN: { icon: RotateCcw, tone: "info" },
  STOP: { icon: Square, tone: "neutral" },
};

/** The autoscaler's latest decisions, newest first. */
export function ScalingCard({
  entries,
}: {
  entries: readonly ScalingLogView[];
}) {
  const { t } = useTranslation("web");

  return (
    <EventsCard
      title={t("overview.scaling.title")}
      empty={t("overview.scaling.empty")}
      all={<ActivityLink section="scaling" />}
    >
      {entries.map((entry) => (
        <EventItem
          key={entry.id}
          {...ACTION_LOOK[entry.action]}
          title={t(`overview.scaling.actions.${entry.action}`, {
            group: entry.groupId,
          })}
          detail={t(`overview.scaling.reasons.${entry.reason}`)}
          at={entry.occurredAt}
        />
      ))}
    </EventsCard>
  );
}
