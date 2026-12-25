import type { JobView } from "@ogcloud/api-client";
import { getJobListQueryKey, useJobList } from "@ogcloud/api-client/react";
import { Button, Meter, Note } from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import type { TFunction } from "i18next";
import { CircleCheck, CircleX, PackagePlus, X } from "lucide-react";
import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { useFailureToast } from "../../errors.ts";
import { useGoneSignal } from "../../leave-guard.tsx";
import { Load } from "../../load.tsx";
import { invalidatePaths } from "../../queries.ts";
import { type PackChoice, packName, usePackImport } from "./pack-import.ts";

const IMPORT = "template.import";
// Events carry the progress too; polling covers those lost to at-most-once delivery (D-0105).
const RUNNING_REFRESH_MS = 3_000;
const RECENT_JOBS = 50;
// A result stays in view this long, so an import that ended before the page looked still tells how; then Activity has it.
const RESULT_MS = 10 * 60_000;

const isActive = (job: JobView) => job.finishedAt == null;

const isRecent = (job: JobView) =>
  job.finishedAt != null && Date.now() - Date.parse(job.finishedAt) < RESULT_MS;

/** A pack on its way to the API; only a file takes long enough to say how much of it went out, from 0 to 1. */
interface Starting {
  name: string;
  sent: number | undefined;
}

/**
 * A group's modpack imports: the one being started, those the controller works on, and the latest results until they
 * are dismissed.
 */
export function useImports(groupId: string, onFinished: () => void) {
  const failed = useFailureToast();
  const client = useQueryClient();
  const importPack = usePackImport();
  const goneSignal = useGoneSignal();
  const [starting, setStarting] = useState<Starting | null>(null);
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
  const jobs = (list.data?.data.items ?? []).filter(
    (job) =>
      job.kind === IMPORT &&
      job.payload.groupId === groupId &&
      (isActive(job) || (isRecent(job) && !dismissed.has(job.id))),
  );

  // A result brings a new version, which the versions below are read again for.
  const finished = jobs.filter((job) => !isActive(job)).length;
  useEffect(() => {
    if (finished > 0) onFinished();
  }, [finished, onFinished]);

  const start = (pack: PackChoice) => {
    const name = packName(pack);
    setStarting({ name, sent: pack.from === "file" ? 0 : undefined });
    const gone = goneSignal();
    importPack(groupId, pack, (sent) => setStarting({ name, sent }), gone)
      .then(() => invalidatePaths(client, [getJobListQueryKey()[0]]))
      .catch((error: unknown) => {
        // Whoever left the page was asked, and knows that the upload stopped.
        if (gone?.aborted !== true) failed(error);
      })
      .finally(() => setStarting(null));
  };
  const dismiss = (jobId: string) =>
    setDismissed((ids) => new Set(ids).add(jobId));
  return { starting, jobs, start, dismiss };
}

function resultTitle(job: JobView, t: TFunction<"web">): string {
  return job.state === "SUCCEEDED"
    ? t("templates.import.done")
    : t("templates.import.failed");
}

/** How a group's imports go, in the controller's own words; a finished one offers its version for use. */
export function ImportStatus({
  imports: { starting, jobs, dismiss },
  activate,
}: {
  imports: ReturnType<typeof useImports>;
  /** Makes a job's version the active one, where that is still to do. */
  activate: (jobId: string) => (() => void) | undefined;
}) {
  const { t } = useTranslation("web");
  const latest = jobs[0];
  const importing = t("templates.import.running");
  return (
    <>
      {/* Only a start and an end are announced: the notes below change with every file. */}
      <p role="status" className="sr-only">
        {starting !== null || (latest !== undefined && isActive(latest))
          ? importing
          : latest === undefined
            ? null
            : `${resultTitle(latest, t)}. ${latest.message}`}
      </p>
      {starting === null && jobs.length === 0 ? null : (
        <div className="flex flex-col gap-2">
          {starting === null ? null : (
            <Note
              tone="info"
              icon={PackagePlus}
              action={
                starting.sent === undefined ? undefined : (
                  <span className="inline-flex items-center gap-2.5 tabular-nums">
                    <Meter kind="progress" value={starting.sent} max={1} />
                    {t("templates.import.sent", {
                      percent: Math.floor(starting.sent * 100),
                    })}
                  </span>
                )
              }
            >
              <ImportLines
                title={importing}
                message={
                  starting.sent === undefined
                    ? starting.name
                    : t("templates.import.uploading", { name: starting.name })
                }
              />
            </Note>
          )}
          {jobs.map((job) =>
            isActive(job) ? (
              <Note
                key={job.id}
                tone="info"
                icon={PackagePlus}
                action={
                  job.totalSteps === 0 ? undefined : (
                    <Load
                      kind="progress"
                      value={job.completedSteps}
                      max={job.totalSteps}
                    />
                  )
                }
              >
                <ImportLines
                  title={importing}
                  message={job.message || t("templates.import.queued")}
                />
              </Note>
            ) : (
              <FinishedImport
                key={job.id}
                job={job}
                activate={activate(job.id)}
                onDismiss={() => dismiss(job.id)}
              />
            ),
          )}
        </div>
      )}
    </>
  );
}

function FinishedImport({
  job,
  activate,
  onDismiss,
}: {
  job: JobView;
  activate: (() => void) | undefined;
  onDismiss: () => void;
}) {
  const { t } = useTranslation("web");
  const succeeded = job.state === "SUCCEEDED";
  return (
    <Note
      tone={succeeded ? "success" : "danger"}
      icon={succeeded ? CircleCheck : CircleX}
      action={
        <span className="flex items-center gap-2">
          {succeeded && activate !== undefined ? (
            <Button size="sm" onClick={activate}>
              {t("templates.activate")}
            </Button>
          ) : null}
          <Button size="sm" kind="ghost" iconOnly icon={X} onClick={onDismiss}>
            {t("templates.import.dismiss")}
          </Button>
        </span>
      }
    >
      <ImportLines title={resultTitle(job, t)} message={job.message} />
    </Note>
  );
}

function ImportLines({ title, message }: { title: string; message: string }) {
  return (
    <span className="flex flex-col gap-0.5">
      <span className="font-label">{title}</span>
      <span className="break-words text-text-2">{message}</span>
    </span>
  );
}
