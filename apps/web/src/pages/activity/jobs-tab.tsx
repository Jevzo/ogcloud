import type { JobView } from "@ogcloud/api-client";
import { getJobListQueryKey, useJobListHook } from "@ogcloud/api-client/react";
import { Badge, columnsFor, DataTable, EmptyState } from "@ogcloud/ui";
import { ListChecks } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { agoColumn, monoColumn } from "../../columns.tsx";
import { loadFailure } from "../../errors.ts";
import { isActive, JOB_LOOK, jobSubject, useJobKind } from "../../jobs.tsx";
import { ListCard } from "../../list-page.tsx";
import { Load } from "../../load.tsx";
import { usePaged } from "../../paged.ts";
import { placeholderJob } from "../../placeholders.ts";
import { RUNNING_REFRESH_MS } from "../../timing.ts";

const IDLE_REFRESH_MS = 60_000;
const columns = columnsFor<JobView>();

/** Long-running operations the controller runs step by step (D-0039), with their progress. */
export function JobsTab() {
  const { t } = useTranslation("web");
  const kindOf = useJobKind();
  const fetchJobs = useJobListHook();
  const jobs = usePaged(getJobListQueryKey(), fetchJobs, {
    // A new job announces itself; one that runs is followed closely.
    refetchInterval: (loaded) =>
      loaded.some(isActive) ? RUNNING_REFRESH_MS : IDLE_REFRESH_MS,
  });

  const jobColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor(
          (job) => {
            const kind = kindOf(job.kind);
            const subject = jobSubject(job);
            return subject === undefined
              ? kind
              : t("activity.jobs.kindFor", { kind, subject });
          },
          {
            id: "kind",
            header: () => t("activity.jobs.kind"),
            meta: { text: "short" },
          },
        ),
        columns.accessor("state", {
          header: () => t("groups.columns.state"),
          cell: (cell) => (
            <Badge {...JOB_LOOK[cell.getValue()]}>
              {t(`activity.jobs.state.${cell.getValue()}`)}
            </Badge>
          ),
        }),
        columns.accessor("completedSteps", {
          header: () => t("activity.jobs.progress"),
          meta: { numeric: true },
          cell: (cell) => (
            <Load
              kind="progress"
              value={cell.getValue()}
              max={cell.row.original.totalSteps}
            />
          ),
        }),
        columns.accessor("message", {
          header: () => t("activity.jobs.message"),
          meta: { text: "rest" },
          cell: (cell) => (
            <span className="text-text-2">{cell.getValue()}</span>
          ),
        }),
        monoColumn(
          columns,
          "createdBy",
          t("templates.columns.by"),
          (job) => job.createdBy,
          true,
        ),
        agoColumn(
          columns,
          "createdAt",
          t("activity.audit.when"),
          (job) => job.createdAt,
        ),
      ]),
    [t, kindOf],
  );

  return (
    <ListCard paged={jobs}>
      <DataTable
        label={t("activity.tabs.jobs")}
        data={jobs.items}
        failure={loadFailure(jobs, t)}
        columns={jobColumns}
        getRowId={(job) => job.id}
        placeholder={placeholderJob}
        loading={jobs.pending}
        partial={jobs.hasMore}
        fills
        empty={
          <EmptyState
            icon={ListChecks}
            title={t("activity.jobs.empty")}
            description={t("activity.jobs.emptyDescription")}
          />
        }
      />
    </ListCard>
  );
}
