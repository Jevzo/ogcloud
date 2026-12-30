import { ApiConnectionContext } from "@ogcloud/api-client/react";
import { Button, Meter, Note } from "@ogcloud/ui";
import { Upload as UploadIcon } from "lucide-react";
import { useContext, useEffect, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { uploadWithProgress } from "./files.ts";
import { useFormat } from "./format.ts";
import { LeaveGuard } from "./leave-guard.tsx";

/** A page's way to send files, one at a time; draw its {@link UploadNote}, or at least its {@link UploadGuard}. */
export interface Uploads {
  /** What is going out, and how much of it did, from 0 to 1. */
  running: { name: string; share: number } | null;
  /** Answers undefined for one that somebody stopped, with `cancel` or by leaving the page: they know. */
  send: <T>(
    file: File,
    path: string,
    contentType: string,
  ) => Promise<T | undefined>;
  cancel: () => void;
  /** Read as somebody is about to leave, before the page is drawn again. */
  isSending: () => boolean;
}

export function useUploads(): Uploads {
  const connection = useContext(ApiConnectionContext);
  const [running, setRunning] = useState<Uploads["running"]>(null);
  const sending = useRef<AbortController>(null);
  // Nothing would show how it goes once the page is gone.
  useEffect(() => () => sending.current?.abort(), []);

  const send: Uploads["send"] = async (file, path, contentType) => {
    if (connection === null)
      throw new Error("Files are sent from inside the app shell only");
    const { name } = file;
    const controller = new AbortController();
    sending.current = controller;
    setRunning({ name, share: 0 });
    try {
      return await uploadWithProgress(
        connection,
        path,
        file,
        contentType,
        (sent, total) =>
          setRunning({ name, share: total === 0 ? 0 : sent / total }),
        controller.signal,
      );
    } catch (error) {
      if (controller.signal.aborted) return undefined;
      throw error;
    } finally {
      sending.current = null;
      setRunning(null);
    }
  };
  return {
    running,
    send,
    cancel: () => sending.current?.abort(),
    isSending: () => sending.current !== null,
  };
}

/** Asks before leaving a page whose upload is still going out, since it ends with the page. */
export function UploadGuard({ uploads }: { uploads: Uploads }) {
  const { t } = useTranslation("web");
  return (
    <LeaveGuard
      when={uploads.isSending}
      title={t("uploads.leaveTitle")}
      description={t("uploads.leaveDescription")}
      confirmLabel={t("uploads.leave")}
    />
  );
}

/** What is going out and how far it is, with a way to stop it; nothing while there is nothing to send. */
export function UploadNote({ uploads }: { uploads: Uploads }) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const { running, cancel } = uploads;
  const title =
    running === null ? null : t("uploads.running", { name: running.name });
  return (
    <>
      <UploadGuard uploads={uploads} />
      {/* Announced once, not with every percent. */}
      <p role="status" className="sr-only">
        {title}
      </p>
      {running === null ? null : (
        <Note
          tone="info"
          icon={UploadIcon}
          action={
            <span className="inline-flex items-center gap-4">
              <span className="inline-flex items-center gap-2.5 tabular-nums">
                <Meter kind="progress" value={running.share} max={1} />
                {format.percent(running.share)}
              </span>
              <Button size="sm" onClick={cancel}>
                {t("uploads.cancel")}
              </Button>
            </span>
          }
        >
          <span className="break-words font-label">{title}</span>
        </Note>
      )}
    </>
  );
}
