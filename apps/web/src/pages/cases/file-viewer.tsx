import type { CaseFileView } from "@ogcloud/api-client";
import { useCaseDeleteFile } from "@ogcloud/api-client/react";
import { Button, ConfirmDialog, Dialog } from "@ogcloud/ui";
import { ChevronLeft, ChevronRight, Trash2 } from "lucide-react";
import { useEffect, useEffectEvent, useState } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { useFormat } from "../../format.ts";
import { useHeld } from "../../held.ts";
import { useMayDelete } from "../../permissions.ts";
import { useModeratorName } from "../moderation/punishment-look.tsx";
import { useRereadCases } from "./case-actions.tsx";
import { FileFrame, ShownFile } from "./shown-file.tsx";

const STEPS: Readonly<Record<string, number>> = {
  ArrowLeft: -1,
  ArrowRight: 1,
};

/** One of a case's files as large as the screen allows, with the way to the next one. */
export function FileViewer({
  caseId,
  files,
  file,
  canWrite,
  onShow,
}: {
  caseId: string;
  /** In the order they are leafed through. */
  files: readonly CaseFileView[];
  file: CaseFileView | undefined;
  canWrite: boolean;
  /** Shows another one, or closes. */
  onShow: (file: CaseFileView | undefined) => void;
}) {
  const { t } = useTranslation("web");
  const { t: ui } = useTranslation("ui");
  const format = useFormat();
  const moderatorName = useModeratorName();
  const mayDelete = useMayDelete();
  const remove = useCaseDeleteFile({
    mutation: { onSettled: useRereadCases() },
  });
  const send = useSend(remove.mutateAsync, {
    record: () => file?.name ?? "",
    done: t("delete.done", { name: file?.name }),
    onDone: () => onShow(undefined),
  });
  const [deleting, setDeleting] = useState(false);
  const open = file !== undefined && !deleting;
  // It stays in the dialog while that closes.
  const held = useHeld(file ?? null);

  const at = files.findIndex(({ id }) => id === held?.id);
  const leaf = (step: number) =>
    onShow(files.at((at + step) % files.length) ?? file);
  const onKey = useEffectEvent((event: KeyboardEvent) => {
    const step = STEPS[event.key];
    if (step === undefined || files.length < 2) return;
    // There the arrows wind a video, or scroll a picture that is shown in full.
    if (
      event.target instanceof HTMLVideoElement ||
      (event.target instanceof Element && event.target.ariaPressed === "true")
    )
      return;
    leaf(step);
  });
  useEffect(() => {
    if (!open) return;
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [open]);

  if (held === null) return null;
  return (
    <>
      <Dialog
        size="picture"
        open={open}
        onOpenChange={(next) => (next ? undefined : onShow(undefined))}
        title={<span className="block truncate">{held.name}</span>}
        description={t("cases.files.by", {
          name: moderatorName(held.addedBy),
          size: format.bytes(held.sizeBytes),
        })}
        footer={
          <>
            {files.length < 2 ? null : (
              <div className="mr-auto flex items-center gap-2">
                <Button icon={ChevronLeft} iconOnly onClick={() => leaf(-1)}>
                  {t("cases.files.previous")}
                </Button>
                <Button icon={ChevronRight} iconOnly onClick={() => leaf(1)}>
                  {t("cases.files.next")}
                </Button>
                <span aria-live="polite" className="text-small text-text-2">
                  {t("cases.files.place", { at: at + 1, count: files.length })}
                </span>
              </div>
            )}
            {canWrite && mayDelete(held.addedBy) ? (
              <Button icon={Trash2} onClick={() => setDeleting(true)}>
                {t("cases.files.delete.action")}
              </Button>
            ) : null}
            <Button onClick={() => onShow(undefined)}>
              {ui("actions.close")}
            </Button>
          </>
        }
      >
        <FileFrame>
          <ShownFile key={held.id} caseId={caseId} file={held} whole />
        </FileFrame>
      </Dialog>
      <ConfirmDialog
        open={deleting}
        onOpenChange={setDeleting}
        danger
        title={t("delete.title", { name: held.name })}
        description={t("cases.files.delete.description")}
        confirmLabel={t("cases.files.delete.action")}
        onConfirm={() => send({ id: caseId, file: held.id })}
      />
    </>
  );
}
