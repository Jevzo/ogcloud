import {
  type GroupViewType,
  getTemplateDownloadGetUrl,
  getTemplateUploadUrl,
  type RuntimeProfileView,
  type TemplateVersionView,
} from "@ogcloud/api-client";
import {
  ApiConnectionContext,
  getGroupGetQueryKey,
  getTemplateListQueryKey,
  useTemplateDelete,
  useTemplateDownloadTicket,
  useTemplateList,
  useTemplatePromote,
} from "@ogcloud/api-client/react";
import {
  Badge,
  Button,
  Card,
  ConfirmDialog,
  columnsFor,
  DataTable,
  EmptyState,
  FileButton,
  Note,
  useToast,
} from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import {
  CircleCheck,
  Download,
  FileArchive,
  PackagePlus,
  Trash2,
  TriangleAlert,
  Undo2,
  Upload,
} from "lucide-react";
import { useCallback, useContext, useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { agoColumn, monoColumn } from "../../columns.tsx";
import {
  loadFailure,
  useConfirmFailure,
  useFailureToast,
} from "../../errors.ts";
import { openDownload, uploadWithProgress } from "../../files.ts";
import { useFormat } from "../../format.ts";
import { useGoneSignal } from "../../leave-guard.tsx";
import { usePendingAction } from "../../pending-action.ts";
import { useCan } from "../../permissions.ts";
import { placeholderTemplate } from "../../placeholders.ts";
import { invalidatePaths } from "../../queries.ts";
import { LIVE_REFRESH_MS } from "../../timing.ts";
import { UploadGuard } from "../../upload-guard.tsx";
import { ImportDialog } from "./import-dialog.tsx";
import { ImportStatus, useImports } from "./import-status.tsx";
import { takesPacks } from "./pack-import.ts";

const GZIP = "application/gzip";
const SHORT_HASH = 12;
const columns = columnsFor<TemplateVersionView>();

interface TemplatesPanelProps {
  groupId: string;
  /** Whether its tab shows; it stays mounted behind the other. */
  open: boolean;
  type: GroupViewType;
  /** What the group runs, once it is known: modpacks need a mod loader. */
  profile: RuntimeProfileView | undefined;
  /** The save of a STATIC group's server becomes the active version, while it runs and when it stops (D-0123, D-0323). */
  mayStillSave: boolean;
}

/** A group's template versions (D-0042): upload a new one, make one active, download or delete the rest. */
export function TemplatesPanel({
  groupId,
  open,
  type,
  profile,
  mayStillSave,
}: TemplatesPanelProps) {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
  const keepOpen = useConfirmFailure();
  const format = useFormat();
  const client = useQueryClient();
  const connection = useContext(ApiConnectionContext);
  const canWrite = useCan("templates:write");
  // A server's own push reaches no open page by itself.
  const versions = useTemplateList(groupId, {
    query: { refetchInterval: open ? LIVE_REFRESH_MS : false },
  });
  const [progress, setProgress] = useState<number | null>(null);
  const pending = usePendingAction<
    "activate" | "delete",
    TemplateVersionView
  >();
  const refresh = useCallback(
    () =>
      invalidatePaths(client, [
        getTemplateListQueryKey(groupId)[0],
        getGroupGetQueryKey(groupId)[0],
      ]),
    [client, groupId],
  );
  const [importing, setImporting] = useState(false);
  const imports = useImports(groupId, refresh);
  const goneSignal = useGoneSignal();
  const uploading =
    progress !== null || typeof imports.starting?.sent === "number";
  const ticket = useTemplateDownloadTicket();
  const promote = useTemplatePromote({ mutation: { onSettled: refresh } });
  const remove = useTemplateDelete({ mutation: { onSettled: refresh } });
  const rows = [...(versions.data?.data ?? [])].sort((a, b) =>
    b.createdAt.localeCompare(a.createdAt),
  );
  const active = rows.find((version) => version.active);
  const short = (version: TemplateVersionView) =>
    version.sha256.slice(0, SHORT_HASH);

  const upload = (file: File) => {
    if (connection === null) return;
    setProgress(0);
    const gone = goneSignal();
    uploadWithProgress<TemplateVersionView>(
      connection,
      getTemplateUploadUrl(groupId),
      file,
      GZIP,
      (sent, total) => setProgress(total === 0 ? 0 : sent / total),
      gone,
    )
      .then(
        () =>
          toast({
            message:
              type === "STATIC"
                ? t("templates.uploadedActive")
                : t("templates.uploaded"),
          }),
        (error: unknown) => {
          // Whoever left the page was asked, and knows that the upload stopped.
          if (gone?.aborted !== true) failed(error);
        },
      )
      .finally(() => {
        setProgress(null);
        void refresh();
      });
  };
  const download = (version: TemplateVersionView) => {
    // Not through callbacks of mutate, which only the last of several downloads would get.
    ticket
      .mutateAsync({ groupId, versionId: version.id })
      .then(
        ({ data }) =>
          openDownload(getTemplateDownloadGetUrl({ ticket: data.ticket })),
        failed,
      );
  };

  const versionColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor("sha256", {
          header: () => t("templates.columns.version"),
          cell: (cell) => (
            <span className="flex items-center gap-2">
              <span className="font-mono text-mono">
                {cell.getValue().slice(0, SHORT_HASH)}
              </span>
              {cell.row.original.active ? (
                <Badge tone="success" icon={CircleCheck}>
                  {t("templates.active")}
                </Badge>
              ) : null}
            </span>
          ),
        }),
        columns.accessor("source", {
          header: () => t("templates.columns.source"),
          cell: (cell) => (
            <span className="text-text-2">
              {t(`templates.source.${cell.getValue()}`)}
            </span>
          ),
        }),
        columns.accessor("sizeBytes", {
          header: () => t("templates.columns.size"),
          meta: { numeric: true },
          cell: (cell) => (
            <span className="text-text-2">{format.bytes(cell.getValue())}</span>
          ),
        }),
        agoColumn(
          columns,
          "createdAt",
          t("templates.columns.created"),
          (version) => version.createdAt,
        ),
        monoColumn(
          columns,
          "createdBy",
          t("templates.columns.by"),
          (version) => version.createdBy,
        ),
      ]),
    [t, format],
  );

  return (
    <div className="flex flex-col gap-6">
      <UploadGuard when={() => uploading} />
      {mayStillSave ? (
        <Note tone="warning" icon={TriangleAlert}>
          {t("templates.staticWarning")}
        </Note>
      ) : null}
      <ImportStatus
        imports={imports}
        activate={(jobId) => {
          // The imported version has its job's id (D-0273).
          const version = rows.find(({ id }) => id === jobId);
          return !canWrite || version === undefined || version.active
            ? undefined
            : () => pending.open("activate", version);
        }}
      />
      <Card
        flush
        title={t("templates.title")}
        actions={
          canWrite ? (
            <>
              {takesPacks(profile) ? (
                <Button
                  size="sm"
                  icon={PackagePlus}
                  disabled={imports.starting !== null}
                  onClick={() => setImporting(true)}
                >
                  {t("templates.import.open")}
                </Button>
              ) : null}
              <FileButton
                size="sm"
                accept=".tar.gz,.tgz,application/gzip"
                icon={Upload}
                loading={progress !== null}
                onPick={upload}
              >
                {progress === null
                  ? t("templates.upload")
                  : t("templates.uploading", {
                      percent: format.percent(progress),
                    })}
              </FileButton>
            </>
          ) : undefined
        }
      >
        <p className="mb-2 px-4 text-small text-text-3">
          {type === "STATIC"
            ? t("templates.descriptionStatic")
            : t("templates.descriptionDynamic")}
        </p>
        <DataTable
          label={t("templates.title")}
          data={rows}
          failure={loadFailure(versions, t)}
          columns={versionColumns}
          getRowId={(version) => version.id}
          placeholder={placeholderTemplate}
          actions={(version) => ({
            inline: [
              {
                label: t("templates.download"),
                icon: Download,
                onPress: () => download(version),
              },
              ...(canWrite && !version.active
                ? [
                    {
                      label: t("templates.activate"),
                      icon: Undo2,
                      onPress: () => pending.open("activate", version),
                    },
                  ]
                : []),
            ],
            menu: [
              [
                {
                  label: t("templates.download"),
                  icon: Download,
                  onSelect: () => download(version),
                },
                ...(canWrite && !version.active
                  ? [
                      {
                        label: t("templates.activate"),
                        icon: Undo2,
                        onSelect: () => pending.open("activate", version),
                      },
                    ]
                  : []),
              ],
              ...(canWrite && !version.active
                ? [
                    [
                      {
                        label: t("templates.delete"),
                        icon: Trash2,
                        danger: true,
                        onSelect: () => pending.open("delete", version),
                      },
                    ],
                  ]
                : []),
            ],
          })}
          loading={versions.isPending}
          empty={
            <EmptyState
              icon={FileArchive}
              title={t("templates.empty")}
              description={t("templates.emptyDescription")}
            />
          }
        />
      </Card>
      {takesPacks(profile) ? (
        <ImportDialog
          open={importing}
          onOpenChange={setImporting}
          profile={profile}
          submitLabel={t("templates.import.submit")}
          effect={
            type === "STATIC" ? (
              <Note tone="warning" icon={TriangleAlert}>
                {t("templates.import.effectStatic")}
              </Note>
            ) : (
              <p className="text-text-2">
                {t("templates.import.effectDynamic")}
              </p>
            )
          }
          onPick={imports.start}
        />
      ) : null}
      <ConfirmDialog
        open={pending.isOpen("activate")}
        onOpenChange={pending.onOpenChange}
        title={t("templates.activateTitle", {
          version: pending.target === undefined ? "" : short(pending.target),
        })}
        description={
          active !== undefined &&
          pending.target !== undefined &&
          pending.target.createdAt < active.createdAt
            ? t("templates.rollbackDescription")
            : t("templates.activateDescription")
        }
        confirmLabel={t("templates.activate")}
        onConfirm={() =>
          pending.target === undefined
            ? undefined
            : promote
                .mutateAsync({
                  groupId,
                  data: { versionId: pending.target.id },
                })
                .then(
                  () => toast({ message: t("templates.activated") }),
                  keepOpen,
                )
        }
      />
      <ConfirmDialog
        open={pending.isOpen("delete")}
        onOpenChange={pending.onOpenChange}
        title={t("templates.deleteTitle")}
        description={t("templates.deleteDescription")}
        confirmLabel={t("templates.delete")}
        typedName={pending.target === undefined ? "" : short(pending.target)}
        onConfirm={() =>
          pending.target === undefined
            ? undefined
            : remove
                .mutateAsync({ groupId, versionId: pending.target.id })
                .then(
                  () => toast({ message: t("templates.deleted") }),
                  keepOpen,
                )
        }
      />
    </div>
  );
}
