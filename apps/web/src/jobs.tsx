import type { JobView } from "@ogcloud/api-client";
import { getJobListQueryKey, useJobList } from "@ogcloud/api-client/react";
import { Button, Note, type Tone } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import {
  CircleCheck,
  CircleDashed,
  CircleX,
  LoaderCircle,
  type LucideIcon,
  X,
} from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { type SendOptions, useSend } from "./errors.ts";
import { Load } from "./load.tsx";
import { useRuntimeName } from "./pages/network/runtime-names.ts";
import { useCanOpen } from "./permissions.ts";
import { invalidatePaths } from "./queries.ts";
import { HOUR_MS, MINUTE_MS, RUNNING_REFRESH_MS } from "./timing.ts";

// The API names kinds as dotted strings (the domain's JobKinds); the catalog cannot use dots in keys.
const LABELS = {
  "group.restart": "groupRestart",
  "group.delete": "groupDelete",
  "network.restart": "networkRestart",
  "forwarding.rotate": "forwardingRotate",
  "bundle.rollout": "bundleRollout",
  "template.import": "templateImport",
} as const;

type JobKind = keyof typeof LABELS;

export const JOB_LOOK = {
  QUEUED: { tone: "neutral", icon: CircleDashed },
  RUNNING: { tone: "info", icon: LoaderCircle },
  SUCCEEDED: { tone: "success", icon: CircleCheck },
  FAILED: { tone: "danger", icon: CircleX },
} as const satisfies Record<JobView["state"], { tone: Tone; icon: LucideIcon }>;

export const isActive = (job: JobView): boolean => job.finishedAt == null;

/** The group or the runtime a job is about, or none for one about the whole network. */
const jobSubject = ({ payload }: JobView): string | undefined =>
  payload.groupId ?? payload.profileId;

/** What a job is called: its kind, by the API's name where that is newer than this dashboard, and what it is about. */
export function useJobName(): {
  kindOf: (job: JobView) => string;
  nameOf: (job: JobView, kind?: string) => string;
} {
  const { t } = useTranslation("web");
  const runtimeName = useRuntimeName();
  const kindOf = useCallback(
    ({ kind }: JobView) =>
      Object.hasOwn(LABELS, kind)
        ? t(`activity.jobs.kinds.${LABELS[kind as JobKind]}`)
        : kind,
    [t],
  );
  const nameOf = useCallback(
    (job: JobView, kind = kindOf(job)) => {
      const { groupId, profileId } = job.payload;
      const subject =
        profileId === undefined ? groupId : runtimeName(profileId);
      return subject === undefined
        ? kind
        : t("activity.jobs.kindFor", { kind, subject });
    },
    [t, kindOf, runtimeName],
  );
  return { kindOf, nameOf };
}

/**
 * Starts a job and says so, with the way to where all of them stand. The jobs are read again at once, since a page's
 * note about its own would otherwise wait for the live event.
 */
export function useStartJob<A, R>(
  start: (sent: A) => Promise<R>,
  started: (sent: A) => string,
  record?: SendOptions<A, R>["record"],
): (sent: A) => Promise<boolean> {
  const { t } = useTranslation("web");
  const client = useQueryClient();
  const navigate = useNavigate();
  const canOpen = useCanOpen("/activity");
  return useSend(start, {
    record,
    done: (_, sent) => ({
      message: started(sent),
      ...(canOpen && {
        action: {
          label: t("actions.show"),
          onPress: () =>
            void navigate({ to: "/activity", search: { section: "jobs" } }),
        },
      }),
    }),
    onDone: () => void invalidatePaths(client, [getJobListQueryKey()[0]]),
  });
}

const RECENT_JOBS = 50;
// A result stays in view for a while, so whoever comes back still reads it, a failure for longer; then Activity has it.
const RESULT_MS: Partial<Record<JobView["state"], number>> = {
  SUCCEEDED: 10 * MINUTE_MS,
  FAILED: HOUR_MS,
};

const isRecent = ({ state, finishedAt }: JobView) =>
  finishedAt != null &&
  Date.now() - Date.parse(finishedAt) < (RESULT_MS[state] ?? 0);

const isSameWork = (a: JobView, b: JobView) =>
  a.kind === b.kind && jobSubject(a) === jobSubject(b);

interface JobNotesProps {
  /** The kinds that belong to the page. */
  kinds: readonly JobKind[];
  /** Only the jobs about this group. */
  groupId?: string;
  /** Called once one ends, for what the page shows is then out of date; a stable function. */
  onFinished?: () => void;
  /** What is left to do about a job that ended, such as using the version it made. */
  next?: (job: JobView) => { label: string; onPress: () => void } | undefined;
}

/**
 * How the jobs a page starts go (D-0039): those that run, and lately ended ones until they are dismissed or the same
 * is started again with nothing left to do about them. All of them stand under Activity.
 */
export function JobNotes({ kinds, groupId, onFinished, next }: JobNotesProps) {
  const { t } = useTranslation("web");
  const { kindOf, nameOf } = useJobName();
  const [dismissed, setDismissed] = useState<ReadonlySet<string>>(new Set());
  const list = useJobList(
    { limit: RECENT_JOBS },
    {
      query: {
        refetchInterval: (query) =>
          query.state.data?.data.items.some(isActive)
            ? RUNNING_REFRESH_MS
            : false,
      },
    },
  );
  // The newest first, as the API lists them.
  const jobs = (list.data?.data.items ?? []).filter(
    (job, index, all) =>
      kinds.some((kind) => kind === job.kind) &&
      (groupId === undefined || job.payload.groupId === groupId) &&
      (isActive(job) ||
        (isRecent(job) &&
          !dismissed.has(job.id) &&
          (next?.(job) !== undefined ||
            !all.slice(0, index).some((newer) => isSameWork(newer, job))))),
  );
  const finished = jobs.filter((job) => !isActive(job)).length;
  useEffect(() => {
    if (finished > 0) onFinished?.();
  }, [finished, onFinished]);

  const titleOf = (job: JobView) => {
    const kind = t(`jobs.state.${job.state}`, { kind: kindOf(job) });
    return groupId === undefined ? nameOf(job, kind) : kind;
  };
  const latest = jobs[0];
  return (
    <>
      {/* Only a start and an end are announced: the notes below change with every step. */}
      <p role="status" className="sr-only">
        {latest === undefined
          ? null
          : isActive(latest)
            ? titleOf(latest)
            : `${titleOf(latest)}. ${latest.message}`}
      </p>
      {jobs.length === 0 ? null : (
        <div className="flex flex-col gap-2">
          {jobs.map((job) => (
            <JobNote
              key={job.id}
              job={job}
              title={titleOf(job)}
              next={next?.(job)}
              onDismiss={() => setDismissed((ids) => new Set(ids).add(job.id))}
            />
          ))}
        </div>
      )}
    </>
  );
}

function JobNote({
  job,
  title,
  next,
  onDismiss,
}: {
  job: JobView;
  title: string;
  next: ReturnType<NonNullable<JobNotesProps["next"]>>;
  onDismiss: () => void;
}) {
  const { t } = useTranslation("web");
  const { tone, icon } = JOB_LOOK[job.state];
  return (
    <Note
      // The page's colour is the neutral tone's own, on which a note would not stand out.
      tone={tone === "neutral" ? "info" : tone}
      icon={icon}
      action={
        !isActive(job) ? (
          <span className="flex items-center gap-2">
            {next === undefined ? null : (
              <Button size="sm" onClick={next.onPress}>
                {next.label}
              </Button>
            )}
            <Button
              size="sm"
              kind="ghost"
              iconOnly
              icon={X}
              onClick={onDismiss}
            >
              {t("jobs.dismiss")}
            </Button>
          </span>
        ) : job.totalSteps === 0 ? undefined : (
          <Load
            kind="progress"
            value={job.completedSteps}
            max={job.totalSteps}
          />
        )
      }
    >
      <span className="flex flex-col gap-0.5">
        <span className="font-label">{title}</span>
        {job.message === "" ? null : (
          <span className="break-words text-text-2">{job.message}</span>
        )}
      </span>
    </Note>
  );
}
