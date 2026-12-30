import type { CaseDetailsView, CaseFileView } from "@ogcloud/api-client";
import { getCaseAddFileUrl } from "@ogcloud/api-client/react";
import { Card, FileButton, useToast } from "@ogcloud/ui";
import { CirclePlay, ImagePlus } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { useSend } from "../../errors.ts";
import { useFormat } from "../../format.ts";
import { useCan } from "../../permissions.ts";
import { UploadNote, useUploads } from "../../upload.tsx";
import { useRereadCases } from "./case-actions.tsx";
import { isVideo } from "./file-sources.ts";
import { FileViewer } from "./file-viewer.tsx";
import { FileFrame, ShownFile } from "./shown-file.tsx";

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
  const toast = useToast();
  const canWrite = useCan("moderation:write");
  const { files, fileLimits } = details;
  const { id } = details.case;
  const [open, setOpen] = useState<CaseFileView>();
  const newestFirst = files.toReversed();
  const full = files.length >= fileLimits.maxFiles;
  const uploads = useUploads();
  const reread = useRereadCases();
  const add = useSend(
    (file: File) =>
      uploads
        .send<CaseFileView>(
          file,
          getCaseAddFileUrl(id, { name: file.name }),
          BODY_TYPE,
        )
        .finally(() => void reread()),
    {
      record: ({ name }) => name,
      done: (added) =>
        added === undefined
          ? undefined
          : t("cases.files.added", { name: added.name }),
    },
  );
  const pick = (file: File) => {
    if (file.size <= fileLimits.maxSizeBytes) {
      void add(file);
      return;
    }
    toast({
      tone: "danger",
      ofPage: true,
      message: t("cases.files.tooBig", {
        name: file.name,
        size: format.memory(fileLimits.maxSizeBytes),
      }),
    });
  };
  return (
    <Card
      title={t("cases.files.title")}
      actions={
        // Somebody else may add the last one meanwhile; what is being sent then hears so from the API.
        canWrite && !loading && !full ? (
          <FileButton
            size="sm"
            accept={ACCEPTED}
            icon={ImagePlus}
            loading={uploads.running !== null}
            onPick={pick}
          >
            {t("cases.files.add")}
          </FileButton>
        ) : undefined
      }
    >
      <div className="flex flex-col gap-4">
        <UploadNote uploads={uploads} />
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
            {newestFirst.map((file) => (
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
      <FileViewer
        caseId={id}
        files={newestFirst}
        file={open}
        canWrite={canWrite}
        onShow={setOpen}
      />
    </Card>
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
        <FileFrame data-skeleton="">
          {/* A video may weigh hundreds of megabytes, so none of it is fetched before somebody opens it. */}
          {isVideo(file) ? (
            <CirclePlay size={32} strokeWidth={1.5} aria-hidden="true" />
          ) : loading ? null : (
            <ShownFile caseId={caseId} file={file} />
          )}
        </FileFrame>
        <span className="w-full truncate text-small">{file.name}</span>
      </button>
      <span className="text-meta text-text-3">
        <Ago at={file.addedAt} />
      </span>
    </li>
  );
}
