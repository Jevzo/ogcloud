import type { JobView } from "@ogcloud/api-client";
import { getJobListQueryKey, useJobListHook } from "@ogcloud/api-client/react";
import {
  Badge,
  columnsFor,
  DataTable,
  EmptyState,
  type Tone,
} from "@ogcloud/ui";
import {
  CircleCheck,
  CircleDashed,
  CircleX,
  ListChecks,
  LoaderCircle,
  type LucideIcon,
} from "lucide-react";
import { useCallback, useMemo } from "react";
import { useTranslation } from "react-i18next";
import { agoColumn, monoColumn } from "../../columns.tsx";
import { loadFailure } from "../../errors.ts";
import { isActive, jobLabel } from "../../jobs.ts";
import { ListCard } from "../../list-page.tsx";
import { Load } from "../../load.tsx";
import { LoadMore } from "../../load-more.tsx";
import { usePaged } from "../../paged.ts";
import { placeholderJob } from "../../placeholders.ts";
import { RUNNING_REFRESH_MS } from "../../timing.ts";

const IDLE_REFRESH_MS = 60_000;
const columns = columnsFor<JobView>();

const STATE_LOOK: Record<JobView["state"], { tone: Tone; icon: LucideIcon }> = {
  QUEUED: { tone: "neutral", icon: CircleDashed },
  RUNNING: { tone: "info", icon: LoaderCircle },
  SUCCEEDED: { tone: "success", icon: CircleCheck },
  FAILED: { tone: "danger", icon: CircleX },
};

function useKindLabel() {
  const { t } = useTranslation("web");
  return useCallback(
    (job: JobView) => {
      const label = jobLabel(job.kind);
      const subject = job.payload.groupId ?? job.payload.profileId;
      const kind =
        label === undefined ? job.kind : t(`activity.jobs.kinds.${label}`);
      return subject === undefined
        ? kind
        : t("activity.jobs.kindFor", { kind, subject });
    },
    [t],
  );
}

/** Long-running operations the controller runs step by step (D-0039), with their progress. */
export function JobsTab() {
  const { t } = useTranslation("web");
  const kindOf = useKindLabel();
  const fetchJobs = useJobListHook();
  const jobs = usePaged(getJobListQueryKey(), fetchJobs, {
    // A new job announces itself; one that runs is followed closely.
    refetchInterval: (loaded) =>
      loaded.some(isActive) ? RUNNING_REFRESH_MS : IDLE_REFRESH_MS,
  });

  const jobColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor(kindOf, {
          id: "kind",
          header: () => t("activity.jobs.kind"),
          meta: { text: "short" },
        }),
        columns.accessor("state", {
          header: () => t("groups.columns.state"),
          cell: (cell) => (
            <Badge {...STATE_LOOK[cell.getValue()]}>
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
    <ListCard>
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
      <LoadMore paged={jobs} />
    </ListCard>
  );
}
