import { PageHeader, Tabs } from "@ogcloud/ui";
import { getRouteApi } from "@tanstack/react-router";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useAlerts } from "../../alerts.ts";
import { filtersIn } from "../../list-filters.ts";
import { ListPage } from "../../list-page.tsx";
import { ACTIVITY_SECTIONS, type ActivitySection } from "../../navigation.ts";
import { useCan } from "../../permissions.ts";
import { useProblems } from "../../problems.ts";
import { GROUP_ONLY } from "../groups/group-filter.tsx";
import { AlertsTab } from "./alerts-tab.tsx";
import { AUDIT_FILTERS, AuditTab } from "./audit-tab.tsx";
import { JobsTab } from "./jobs-tab.tsx";
import { ScalingTab } from "./scaling-tab.tsx";

/** The Activity page's search: the tab it shows, left out for the default, and its lists' filters. */
export function activitySearch(search: Record<string, unknown>) {
  const section = ACTIVITY_SECTIONS.find((value) => value === search.section);
  return {
    ...(section === undefined ? {} : { section }),
    ...filtersIn(AUDIT_FILTERS, search),
    ...filtersIn(GROUP_ONLY, search),
  };
}

const route = getRouteApi("/app/activity");

/** What happened on the network: changes, scaling decisions, long operations and alerts. */
export function ActivityPage() {
  const { t } = useTranslation("web");
  const waiting = useAlerts().unseen + useProblems().length;
  // Alerts and problems come only to those who may see the overview; to others "No alerts" would read as an all-clear.
  const seesAlerts = useCan("overview:read");
  const navigate = route.useNavigate();
  // What a visit without a tab in its address opens on; alerts that come later move nobody off what they read.
  const [first] = useState<ActivitySection>(waiting > 0 ? "alerts" : "audit");
  const asked = route.useSearch().section ?? first;
  const section = asked === "alerts" && !seesAlerts ? "audit" : asked;
  // The address holds the tab, so a reload stays on it; replaced, so tabs add no history entries.
  const show = (next: ActivitySection) =>
    void navigate({
      search: (current) => ({ ...current, section: next }),
      replace: true,
    });
  return (
    <ListPage fills={section !== "alerts"}>
      <PageHeader title={t("nav.activity")} />
      <Tabs
        label={t("activity.sections")}
        value={section}
        onValueChange={show}
        tabs={[
          {
            value: "audit",
            label: t("activity.tabs.audit"),
            content: <AuditTab />,
          },
          {
            value: "scaling",
            label: t("activity.tabs.scaling"),
            content: <ScalingTab />,
          },
          {
            value: "jobs",
            label: t("activity.tabs.jobs"),
            content: <JobsTab />,
          },
          ...(seesAlerts
            ? [
                {
                  value: "alerts" as const,
                  label:
                    waiting > 0
                      ? t("activity.tabs.alertsWaiting", { count: waiting })
                      : t("activity.tabs.alerts"),
                  content: <AlertsTab />,
                },
              ]
            : []),
        ]}
      />
    </ListPage>
  );
}
