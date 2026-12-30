import type { ProblemView } from "@ogcloud/api-client";
import { Card, cn, EmptyState, type ToastTone } from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { BellOff, Info, TriangleAlert } from "lucide-react";
import { type ReactNode, useEffect } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import {
  ALERT_TONES,
  alertGroup,
  alertMessage,
  type ReceivedAlert,
  useAlerts,
} from "../../alerts.ts";
import { ALL_LINK } from "../../event-item.tsx";
import { useFormat } from "../../format.ts";
import { useCanOpen } from "../../permissions.ts";
import { useProblems } from "../../problems.ts";

/**
 * What is wrong with the platform right now, then the alerts that arrived while the dashboard was open; opening this
 * marks those seen.
 */
export function AlertsTab() {
  const { t } = useTranslation("web");
  const { alerts, markSeen } = useAlerts();
  const problems = useProblems();
  useEffect(() => markSeen(), [markSeen]);

  if (alerts.length === 0 && problems.length === 0) {
    return (
      <EmptyState
        icon={BellOff}
        title={t("activity.alerts.empty")}
        description={t("activity.alerts.emptyDescription")}
      />
    );
  }
  return (
    <div className="flex flex-col gap-6">
      {problems.length === 0 ? null : (
        <Card title={t("activity.alerts.problems")}>
          <ul className="flex flex-col">
            {problems.map((problem) => (
              <Problem key={problem.kind} problem={problem} />
            ))}
          </ul>
        </Card>
      )}
      {alerts.length === 0 ? null : (
        <Card title={t("activity.alerts.arrived")}>
          <ol className="flex flex-col">
            {alerts.map((alert) => (
              <Arrived
                key={`${alert.at}-${alert.subjectId}-${alert.kind}`}
                alert={alert}
              />
            ))}
          </ol>
        </Card>
      )}
    </div>
  );
}

function Problem({ problem }: { problem: ProblemView }) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const detail = problem.detail ?? "";
  // Backups say when the last good one ended.
  const savedAt = new Date(detail);
  const when = Number.isNaN(savedAt.getTime())
    ? detail
    : format.dateTime(savedAt);
  return (
    <Row at={problem.since}>
      <span className="block font-label">
        {t(`problems.${problem.kind}.title`)}
      </span>
      <span className="block max-w-prose text-small text-text-2">
        {t(`problems.${problem.kind}.text`, { detail, when })}
      </span>
    </Row>
  );
}

function Arrived({ alert }: { alert: ReceivedAlert }) {
  const { t } = useTranslation("web");
  const canOpen = useCanOpen("/groups");
  const groupId = alertGroup(alert);
  return (
    <Row at={alert.at} tone={ALERT_TONES[alert.severity]}>
      {alertMessage(t, alert)}
      {groupId === undefined || !canOpen ? null : (
        <Link
          to="/groups/$groupId"
          params={{ groupId }}
          className={cn(ALL_LINK, "ml-2")}
        >
          {t("activity.alerts.group")}
        </Link>
      )}
    </Row>
  );
}

const TONE_TEXT: Record<ToastTone, string> = {
  success: "text-success",
  info: "text-info",
  warning: "text-warning",
  danger: "text-danger",
};

function Row({
  at,
  tone = "danger",
  children,
}: {
  at: string | number | null | undefined;
  tone?: ToastTone;
  children: ReactNode;
}) {
  const Icon = tone === "info" ? Info : TriangleAlert;
  return (
    <li className="flex items-start gap-3 border-border-subtle border-t py-2 first:border-t-0">
      <Icon
        aria-hidden="true"
        size={16}
        className={cn("mt-0.5 shrink-0", TONE_TEXT[tone])}
      />
      <span className="min-w-0 flex-1 break-words">{children}</span>
      <Ago at={at} className="shrink-0 text-meta text-text-3" />
    </li>
  );
}
