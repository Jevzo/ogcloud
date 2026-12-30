import type { JobView } from "@ogcloud/api-client";
import { getJobListQueryKey, useJobListHook } from "@ogcloud/api-client/react";
import { Badge, columnsFor } from "@ogcloud/ui";
import { ListChecks } from "lucide-react";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { ActorName } from "../../actor.tsx";
import { Ago } from "../../ago.tsx";
import { actorColumn, agoColumn } from "../../columns.tsx";
import { DetailRow, Unknown } from "../../details.tsx";
import { isActive, JOB_LOOK, useJobName } from "../../jobs.tsx";
import { GroupLink } from "../../links.tsx";
import { Load } from "../../load.tsx";
import { usePaged } from "../../paged.ts";
import { placeholderJob } from "../../placeholders.ts";
import { RecordList } from "../../record-list.tsx";
import { RUNNING_REFRESH_MS } from "../../timing.ts";

const IDLE_REFRESH_MS = 60_000;
const columns = columnsFor<JobView>();

/** Long-running operations the controller runs step by step (D-0039), with their progress. */
export function JobsTab() {
  const { t } = useTranslation("web");
  const { nameOf } = useJobName();
  const fetchJobs = useJobListHook();
  const jobs = usePaged(getJobListQueryKey(), fetchJobs, {
    // A new job announces itself; one that runs is followed closely.
    refetchInterval: (loaded) =>
      loaded.some(isActive) ? RUNNING_REFRESH_MS : IDLE_REFRESH_MS,
  });

  const jobColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor((job) => nameOf(job), {
          id: "kind",
          header: () => t("activity.jobs.kind"),
          meta: { text: "short" },
        }),
        columns.accessor("state", {
          header: () => t("groups.columns.state"),
          cell: (cell) => <JobState job={cell.row.original} />,
        }),
        columns.accessor("completedSteps", {
          header: () => t("activity.jobs.progress"),
          meta: { numeric: true },
          cell: (cell) => <JobProgress job={cell.row.original} />,
        }),
        columns.accessor("message", {
          header: () => t("activity.jobs.message"),
          meta: { text: "rest" },
          cell: (cell) => (
            <span className="text-text-2">{cell.getValue()}</span>
          ),
        }),
        actorColumn(
          columns,
          "createdBy",
          t("templates.columns.by"),
          (job) => job.createdBy,
        ),
        agoColumn(
          columns,
          "createdAt",
          t("activity.audit.when"),
          (job) => job.createdAt,
        ),
      ]),
    [t, nameOf],
  );

  return (
    <RecordList
      label={t("activity.tabs.jobs")}
      list={jobs}
      columns={jobColumns}
      getRowId={(job) => job.id}
      placeholder={placeholderJob}
      empty={{
        icon: ListChecks,
        title: t("activity.jobs.empty"),
        description: t("activity.jobs.emptyDescription"),
      }}
      drawer={(job) => ({
        title: nameOf(job),
        badges: <JobState job={job} />,
        facts: <JobFacts job={job} />,
      })}
    />
  );
}

function JobState({ job: { state } }: { job: JobView }) {
  const { t } = useTranslation("web");
  return (
    <Badge {...JOB_LOOK[state]}>{t(`activity.jobs.state.${state}`)}</Badge>
  );
}

/** Its steps done, or nothing before anybody knows how many there are. */
function JobProgress({
  job: { completedSteps, totalSteps },
}: {
  job: JobView;
}) {
  return totalSteps === 0 ? (
    <Unknown />
  ) : (
    <Load kind="progress" value={completedSteps} max={totalSteps} />
  );
}

/** A job in full: its whole message, how it was asked for, and when it did what. */
function JobFacts({ job }: { job: JobView }) {
  const { t } = useTranslation("web");
  const { groupId, batchSize } = job.payload;
  return (
    <>
      {groupId === undefined ? null : (
        <DetailRow label={t("groups.columns.group")}>
          <GroupLink id={groupId} />
        </DetailRow>
      )}
      <DetailRow label={t("activity.jobs.progress")}>
        <JobProgress job={job} />
      </DetailRow>
      <DetailRow label={t("activity.jobs.message")}>
        {job.message === "" ? (
          <Unknown />
        ) : (
          <span className="wrap-anywhere">{job.message}</span>
        )}
      </DetailRow>
      {batchSize === undefined ? null : (
        <DetailRow label={t("roll.batch")}>{batchSize}</DetailRow>
      )}
      <DetailRow label={t("templates.columns.by")}>
        <ActorName actor={job.createdBy} />
      </DetailRow>
      <DetailRow label={t("activity.jobs.asked")}>
        <Ago at={job.createdAt} className="" />
      </DetailRow>
      <DetailRow label={t("activity.jobs.started")}>
        <Ago at={job.startedAt} className="" />
      </DetailRow>
      <DetailRow label={t("activity.jobs.finished")}>
        <Ago at={job.finishedAt} className="" />
      </DetailRow>
    </>
  );
}
