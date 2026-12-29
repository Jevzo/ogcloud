import type { CaseDetailsView, CaseFileView } from "@ogcloud/api-client";
import {
  ApiConnectionContext,
  getCaseAddFileUrl,
  useCaseDeleteFile,
} from "@ogcloud/api-client/react";
import {
  Button,
  Card,
  ConfirmDialog,
  Dialog,
  FileButton,
  useToast,
} from "@ogcloud/ui";
import { CirclePlay, ImageOff, ImagePlus, Trash2 } from "lucide-react";
import {
  type ReactNode,
  type SyntheticEvent,
  useContext,
  useRef,
  useState,
} from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { useConfirmFailure, useFailureToast } from "../../errors.ts";
import { uploadWithProgress } from "../../files.ts";
import { useFormat } from "../../format.ts";
import { useGoneSignal } from "../../leave-guard.tsx";
import { useCan, useMayDelete } from "../../permissions.ts";
import { UploadGuard } from "../../upload-guard.tsx";
import { useModeratorName } from "../moderation/punishment-look.tsx";
import { useRereadCases } from "./case-actions.tsx";
import { isPlayed, isVideo, useFileSource } from "./file-sources.ts";

/** What the browser's file chooser offers; what a file really is, the API finds out itself. */
const ACCEPTED = "image/png,image/jpeg,image/webp,video/mp4,video/webm";
const BODY_TYPE = "application/octet-stream";

/** Pictures and videos of what the case is about, which the team collects (D-0363). */
export function CaseFiles({
  details,
  loading,
}: {
  details: CaseDetailsView;
  loading: boolean;
}) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const canWrite = useCan("moderation:write");
  const { files, fileLimits } = details;
  const { id } = details.case;
  const [open, setOpen] = useState<CaseFileView>();
  const full = files.length >= fileLimits.maxFiles;
  return (
    <Card
      title={t("cases.files.title")}
      actions={
        canWrite && !loading ? (
          <AddFile caseId={id} largest={fileLimits.maxSizeBytes} full={full} />
        ) : undefined
      }
    >
      <div className="flex flex-col gap-4">
        {canWrite && !loading ? (
          <p className="text-small text-text-3">
            {full
              ? t("cases.files.full", { count: fileLimits.maxFiles })
              : t("cases.files.hint", {
                  size: format.memory(fileLimits.maxSizeBytes),
                })}
          </p>
        ) : null}
        {files.length === 0 ? (
          <p className="text-small text-text-3">{t("cases.files.none")}</p>
        ) : (
          <ul className="grid grid-cols-[repeat(auto-fill,minmax(var(--container-file-tile),1fr))] gap-4">
            {files.toReversed().map((file) => (
              <FileTile
                key={file.id}
                caseId={id}
                file={file}
                loading={loading}
                onOpen={() => setOpen(file)}
              />
            ))}
          </ul>
        )}
      </div>
      <Viewer
        caseId={id}
        file={open}
        canWrite={canWrite}
        onClose={() => setOpen(undefined)}
      />
    </Card>
  );
}

function AddFile({
  caseId,
  largest,
  full,
}: {
  caseId: string;
  largest: number;
  full: boolean;
}) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const toast = useToast();
  const failed = useFailureToast();
  const reread = useRereadCases();
  const goneSignal = useGoneSignal();
  const connection = useContext(ApiConnectionContext);
  const [progress, setProgress] = useState<number | null>(null);

  const add = (file: File) => {
    if (connection === null) return;
    if (file.size > largest) {
      toast({
        tone: "danger",
        message: t("cases.files.tooBig", {
          name: file.name,
          size: format.memory(largest),
        }),
      });
      return;
    }
    setProgress(0);
    const gone = goneSignal();
    uploadWithProgress<CaseFileView>(
      connection,
      getCaseAddFileUrl(caseId, { name: file.name }),
      file,
      BODY_TYPE,
      (sent, total) => setProgress(total === 0 ? 0 : sent / total),
      gone,
    )
      .then(
        () => toast({ message: t("cases.files.added") }),
        (error: unknown) => {
          // Whoever left the page was asked, and knows that the upload stopped.
          if (gone?.aborted !== true) failed(error);
        },
      )
      .finally(() => {
        setProgress(null);
        void reread();
      });
  };
  // Somebody else may add the last one meanwhile; what is being sent then hears so from the API.
  if (full && progress === null) return null;
  return (
    <>
      <UploadGuard when={() => progress !== null} />
      <FileButton
        size="sm"
        accept={ACCEPTED}
        icon={ImagePlus}
        loading={progress !== null}
        onPick={add}
      >
        {progress === null
          ? t("cases.files.add")
          : t("cases.files.adding", { percent: format.percent(progress) })}
      </FileButton>
    </>
  );
}

function FileTile({
  caseId,
  file,
  loading,
  onOpen,
}: {
  caseId: string;
  file: CaseFileView;
  loading: boolean;
  onOpen: () => void;
}) {
  return (
    <li className="flex min-w-0 flex-col gap-1">
      <button
        type="button"
        onClick={onOpen}
        className="flex min-w-0 flex-col gap-1.5 rounded-control text-left hover:text-accent"
      >
        <Frame data-skeleton="">
          {/* A video may weigh hundreds of megabytes, so none of it is fetched before somebody opens it. */}
          {isVideo(file) ? (
            <CirclePlay size={32} strokeWidth={1.5} aria-hidden="true" />
          ) : loading ? null : (
            <Shown caseId={caseId} file={file} />
          )}
        </Frame>
        <span className="w-full truncate text-small">{file.name}</span>
      </button>
      <span className="text-meta text-text-3">
        <Ago at={file.addedAt} />
      </span>
    </li>
  );
}

function Viewer({
  caseId,
  file,
  canWrite,
  onClose,
}: {
  caseId: string;
  file: CaseFileView | undefined;
  canWrite: boolean;
  onClose: () => void;
}) {
  const { t } = useTranslation("web");
  const { t: ui } = useTranslation("ui");
  const format = useFormat();
  const toast = useToast();
  const keepOpen = useConfirmFailure();
  const moderatorName = useModeratorName();
  const mayDelete = useMayDelete();
  const reread = useRereadCases();
  const remove = useCaseDeleteFile({ mutation: { onSettled: reread } });
  const [deleting, setDeleting] = useState(false);
  // It stays in the dialog while that closes.
  const [last, setLast] = useState(file);
  if (file !== undefined && file !== last) setLast(file);
  if (last === undefined) return null;
  return (
    <>
      <Dialog
        size="picture"
        open={file !== undefined && !deleting}
        onOpenChange={(open) => {
          if (!open) onClose();
        }}
        title={<span className="block truncate">{last.name}</span>}
        description={t("cases.files.by", {
          name: moderatorName(last.addedBy),
          size: format.bytes(last.sizeBytes),
        })}
        footer={
          <>
            {canWrite && mayDelete(last.addedBy) ? (
              <Button icon={Trash2} onClick={() => setDeleting(true)}>
                {t("cases.files.delete.action")}
              </Button>
            ) : null}
            <Button onClick={onClose}>{ui("actions.close")}</Button>
          </>
        }
      >
        <Frame>
          <Shown key={last.id} caseId={caseId} file={last} whole />
        </Frame>
      </Dialog>
      <ConfirmDialog
        open={deleting}
        onOpenChange={setDeleting}
        danger
        title={t("cases.files.delete.title")}
        description={t("cases.files.delete.description", { name: last.name })}
        confirmLabel={t("cases.files.delete.action")}
        onConfirm={() =>
          remove.mutateAsync({ id: caseId, file: last.id }).then(() => {
            onClose();
            toast({ message: t("cases.files.delete.done") });
          }, keepOpen)
        }
      />
    </>
  );
}

/** The place a picture or video is shown in, as wide as a screen's. */
function Frame(props: { children: ReactNode; "data-skeleton"?: string }) {
  return (
    <span
      {...props}
      className="grid aspect-video w-full grid-cols-1 grid-rows-1 place-items-center overflow-hidden rounded-control border border-border-subtle bg-surface-3 text-text-3"
    />
  );
}

/** The picture or video itself, or that it cannot be shown. */
function Shown({
  caseId,
  file,
  whole = false,
}: {
  caseId: string;
  file: CaseFileView;
  /** All of it, and in words when there is nothing to see; else it fills a tile. */
  whole?: boolean;
}) {
  const { t } = useTranslation("web");
  const { url, broken, shown, failed, tryAgain } = useFileSource(caseId, file);
  /** How far a video was when it failed. */
  const place = useRef(0);
  if (broken)
    return (
      <span className="flex flex-col items-center gap-2 p-4 text-center text-small">
        <ImageOff size={32} strokeWidth={1.5} aria-hidden="true" />
        {whole ? (
          <>
            {t("cases.files.broken")}
            <Button size="sm" onClick={tryAgain}>
              {t("errors.retry")}
            </Button>
          </>
        ) : null}
      </span>
    );
  if (url === undefined) return null;
  const look = `size-full ${whole ? "object-contain" : "object-cover"}`;
  if (!isPlayed(file))
    return (
      <img
        src={url}
        alt={whole ? file.name : ""}
        loading="lazy"
        onLoad={shown}
        onError={failed}
        className={look}
      />
    );
  return (
    // biome-ignore lint/a11y/useMediaCaption: nobody writes captions for what a player filmed.
    <video
      src={url}
      controls
      aria-label={file.name}
      onLoadedMetadata={({ currentTarget }) => {
        currentTarget.currentTime = place.current;
        shown();
      }}
      onError={({ currentTarget }) => {
        place.current = currentTarget.currentTime;
        failed();
      }}
      onPlay={returnKeys}
      className={look}
    />
  );
}

/** Chromium keeps every key for its own play button once that was clicked, so Escape would not close the dialog. */
function returnKeys({ currentTarget }: SyntheticEvent<HTMLVideoElement>) {
  if (!currentTarget.matches(":focus-visible"))
    currentTarget.closest<HTMLElement>("[role=dialog]")?.focus();
}
