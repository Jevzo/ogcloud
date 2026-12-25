import type { ProblemView } from "@ogcloud/api-client";
import { Card, EmptyState } from "@ogcloud/ui";
import { BellOff, TriangleAlert } from "lucide-react";
import { type ReactNode, useEffect } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { alertMessage, useAlerts } from "../../alerts.ts";
import { useFormat } from "../../format.ts";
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
              <Row
                key={`${alert.at}-${alert.subjectId}-${alert.kind}`}
                at={alert.at}
              >
                {alertMessage(t, alert)}
              </Row>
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

function Row({
  at,
  children,
}: {
  at: string | number | null | undefined;
  children: ReactNode;
}) {
  return (
    <li className="flex items-start gap-3 border-border-subtle border-t py-2 first:border-t-0">
      <TriangleAlert
        aria-hidden="true"
        size={16}
        className="mt-0.5 shrink-0 text-danger"
      />
      <span className="min-w-0 flex-1 break-words">{children}</span>
      <Ago at={at} className="shrink-0 text-meta text-text-3" />
    </li>
  );
}
