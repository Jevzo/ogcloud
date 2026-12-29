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
import { type ReactNode, useContext, useState } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { useConfirmFailure, useFailureToast } from "../../errors.ts";
import { uploadWithProgress } from "../../files.ts";
import { useFormat } from "../../format.ts";
import { useGoneSignal } from "../../leave-guard.tsx";
import { useCan } from "../../permissions.ts";
import { UploadGuard } from "../../upload-guard.tsx";
import { useModeratorName } from "../moderation/punishment-look.tsx";
import { useRereadCases } from "./case-actions.tsx";
import { type FileSources, isVideo, useFileSources } from "./file-sources.ts";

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
  const sources = useFileSources(id, !loading && files.length > 0);
  const [open, setOpen] = useState<CaseFileView>();
  const full = files.length >= fileLimits.maxFiles;
  return (
    <Card
      title={t("cases.files.title")}
      actions={
        canWrite && !full && !loading ? (
          <AddFile caseId={id} largest={fileLimits.maxSizeBytes} />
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
                file={file}
                sources={sources}
                onOpen={() => setOpen(file)}
              />
            ))}
          </ul>
        )}
      </div>
      <Viewer
        caseId={id}
        file={open}
        sources={sources}
        canDelete={canWrite}
        onClose={() => setOpen(undefined)}
      />
    </Card>
  );
}

function AddFile({ caseId, largest }: { caseId: string; largest: number }) {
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
  file,
  sources,
  onOpen,
}: {
  file: CaseFileView;
  sources: FileSources;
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
          ) : (
            <Shown file={file} sources={sources} fit="object-cover" />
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
  sources,
  canDelete,
  onClose,
}: {
  caseId: string;
  file: CaseFileView | undefined;
  sources: FileSources;
  canDelete: boolean;
  onClose: () => void;
}) {
  const { t } = useTranslation("web");
  const { t: ui } = useTranslation("ui");
  const format = useFormat();
  const toast = useToast();
  const keepOpen = useConfirmFailure();
  const moderatorName = useModeratorName();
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
            {canDelete ? (
              <Button icon={Trash2} onClick={() => setDeleting(true)}>
                {t("cases.files.delete.action")}
              </Button>
            ) : null}
            <Button onClick={onClose}>{ui("actions.close")}</Button>
          </>
        }
      >
        <Frame>
          <Shown file={last} sources={sources} fit="object-contain" explains />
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
      className="grid aspect-video w-full place-items-center overflow-hidden rounded-control border border-border-subtle bg-surface-3 text-text-3"
    />
  );
}

/** The picture or video itself, or that it cannot be shown. */
function Shown({
  file,
  sources,
  fit,
  explains = false,
}: {
  file: CaseFileView;
  sources: FileSources;
  fit: "object-cover" | "object-contain";
  /** Whether to say in words why there is nothing to see. */
  explains?: boolean;
}) {
  const { t } = useTranslation("web");
  const source = sources.of(file);
  if (source === undefined) return null;
  if (source === "broken")
    return (
      <span className="flex flex-col items-center gap-2 p-4 text-center text-small">
        <ImageOff size={32} strokeWidth={1.5} aria-hidden="true" />
        {explains ? t("cases.files.broken") : null}
      </span>
    );
  const shown = {
    src: source.url,
    onError: () => sources.failed(source.url),
    className: `size-full ${fit}`,
  };
  return isVideo(file) ? (
    <video {...shown} controls aria-label={file.name} />
  ) : (
    <img {...shown} alt={explains ? file.name : ""} loading="lazy" />
  );
}
