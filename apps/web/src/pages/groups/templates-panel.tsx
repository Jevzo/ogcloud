import {
  type GroupViewType,
  getTemplateDownloadGetUrl,
  getTemplateUploadUrl,
  type RuntimeProfileView,
  type TemplateVersionView,
} from "@ogcloud/api-client";
import {
  getGroupGetQueryKey,
  getJobListQueryKey,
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
} from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import {
  CircleCheck,
  Download,
  FileArchive,
  PackagePlus,
  TriangleAlert,
  Undo2,
  Upload,
} from "lucide-react";
import { useCallback, useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { actorColumn, monoColumn } from "../../columns.tsx";
import { useDeleteRecord } from "../../delete-action.tsx";
import { loadFailure, useSend } from "../../errors.ts";
import { openDownload } from "../../files.ts";
import { useFormat } from "../../format.ts";
import { JobNotes } from "../../jobs.tsx";
import { usePendingAction } from "../../pending-action.ts";
import { useCan } from "../../permissions.ts";
import { placeholderTemplate } from "../../placeholders.ts";
import { invalidatePaths } from "../../queries.ts";
import { LIVE_REFRESH_MS } from "../../timing.ts";
import { UploadNote, useUploads } from "../../upload.tsx";
import { ImportDialog } from "./import-dialog.tsx";
import { type PackChoice, takesPacks, usePackImport } from "./pack-import.ts";

const GZIP = "application/gzip";
const SHORT_HASH = 12;
const columns = columnsFor<TemplateVersionView>();

/** What tells versions apart that were made alike, and short enough to type. */
const shortHash = ({ sha256 }: TemplateVersionView) =>
  sha256.slice(0, SHORT_HASH);

interface TemplatesPanelProps {
  groupId: string;
  /** Whether its tab shows; it stays mounted behind the other. */
  open: boolean;
  type: GroupViewType;
  /** What the group runs, once it is known: modpacks need a mod loader. */
  profile: RuntimeProfileView | undefined;
  /**
   * What a STATIC group's next server starts from in place of a version made active now: the next save of the server
   * still there (D-0123, D-0323), or the volume, whose files were never saved (D-0320).
   */
  overruledBy: "save" | "volume" | undefined;
  /**
   * Replaces its running servers, which keep the version they started from. None where nothing runs, for others, and for
   * a STATIC group, whose server would save over the version just chosen as it stops.
   */
  restart: (() => void) | undefined;
}

/** A group's template versions (D-0042): upload a new one, make one active, download or delete the rest. */
export function TemplatesPanel({
  groupId,
  open,
  type,
  profile,
  overruledBy,
  restart,
}: TemplatesPanelProps) {
  const { t } = useTranslation("web");
  const format = useFormat();
  // A version has no name: it goes by where it came from and when.
  const nameOf = ({ source, createdAt }: TemplateVersionView) =>
    t("templates.named", {
      source: t(`templates.source.${source}`),
      time: format.dateTime(new Date(createdAt)),
    });
  const client = useQueryClient();
  const canWrite = useCan("templates:write");
  // A server's own push reaches no open page by itself.
  const versions = useTemplateList(groupId, {
    query: { refetchInterval: open ? LIVE_REFRESH_MS : false },
  });
  const pending = usePendingAction<"activate", TemplateVersionView>();
  const refresh = useCallback(
    () =>
      invalidatePaths(client, [
        getTemplateListQueryKey(groupId)[0],
        getGroupGetQueryKey(groupId)[0],
      ]),
    [client, groupId],
  );
  const [importing, setImporting] = useState(false);
  const uploads = useUploads();
  const importPack = usePackImport(uploads.send);
  const startImport = useSend((pack: PackChoice) =>
    importPack(groupId, pack).finally(() =>
      invalidatePaths(client, [getJobListQueryKey()[0]]),
    ),
  );
  const ticket = useTemplateDownloadTicket();
  const promote = useTemplatePromote({ mutation: { onSettled: refresh } });
  const deleteVersion = useTemplateDelete();
  const remove = useDeleteRecord<TemplateVersionView>({
    label: t("templates.delete"),
    name: shortHash,
    description: (version) =>
      t("templates.deleteDescription", { version: nameOf(version) }),
    remove: ({ id }) => deleteVersion.mutateAsync({ groupId, versionId: id }),
    listPaths: [
      getTemplateListQueryKey(groupId)[0],
      getGroupGetQueryKey(groupId)[0],
    ],
  });
  const rows = [...(versions.data?.data ?? [])].sort((a, b) =>
    b.createdAt.localeCompare(a.createdAt),
  );
  const active = rows.find((version) => version.active);

  const upload = useSend(
    (file: File) =>
      uploads
        .send<TemplateVersionView>(file, getTemplateUploadUrl(groupId), GZIP)
        .finally(refresh),
    {
      done: (uploaded) =>
        uploaded === undefined
          ? undefined
          : overruledBy !== undefined
            ? {
                message: t(`templates.overruled.${overruledBy}.uploaded`),
                tone: "warning",
              }
            : t(
                type === "STATIC"
                  ? "templates.uploadedActive"
                  : "templates.uploaded",
              ),
    },
  );
  const download = useSend(
    ({ id }: TemplateVersionView) =>
      ticket.mutateAsync({ groupId, versionId: id }),
    {
      record: nameOf,
      onDone: ({ data }) =>
        openDownload(getTemplateDownloadGetUrl({ ticket: data.ticket })),
    },
  );
  const activate = useSend(
    ({ id }: TemplateVersionView) =>
      promote.mutateAsync({ groupId, data: { versionId: id } }),
    {
      record: nameOf,
      done: (_, version) => ({
        message: t(
          overruledBy === undefined
            ? "templates.activated"
            : `templates.overruled.${overruledBy}.activated`,
          { version: nameOf(version) },
        ),
        ...(overruledBy !== undefined && { tone: "warning" }),
        ...(restart !== undefined && {
          // Its dialog is the page's.
          ofPage: true,
          action: { label: t("groups.actions.restart"), onPress: restart },
        }),
      }),
    },
  );

  const versionColumns = useMemo(
    () =>
      columns.columns([
        columns.accessor("createdAt", {
          header: () => t("fields.created"),
          cell: (cell) => (
            <span className="flex items-center gap-2">
              <Ago at={cell.getValue()} className="font-label" />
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
        actorColumn(
          columns,
          "createdBy",
          t("fields.by"),
          (version) => version.createdBy,
        ),
        columns.accessor("sizeBytes", {
          header: () => t("fields.size"),
          meta: { numeric: true },
          cell: (cell) => (
            <span className="text-text-2">{format.bytes(cell.getValue())}</span>
          ),
        }),
        monoColumn(
          columns,
          "version",
          t("templates.columns.version"),
          shortHash,
        ),
      ]),
    [t, format],
  );

  return (
    <div className="flex flex-col gap-6">
      {overruledBy === "save" ? (
        <Note tone="warning" icon={TriangleAlert}>
          {t("templates.staticWarning")}
        </Note>
      ) : null}
      <UploadNote uploads={uploads} />
      <JobNotes
        kinds={["template.import"]}
        groupId={groupId}
        onFinished={refresh}
        next={({ id }) => {
          // The imported version has its job's id (D-0273).
          const version = rows.find((row) => row.id === id);
          return !canWrite || version === undefined || version.active
            ? undefined
            : {
                label: t("templates.activate"),
                onPress: () => pending.open("activate", version),
              };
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
                  disabled={uploads.running !== null}
                  onClick={() => setImporting(true)}
                >
                  {t("templates.import.open")}
                </Button>
              ) : null}
              <FileButton
                size="sm"
                accept=".tar.gz,.tgz,application/gzip"
                icon={Upload}
                loading={uploads.running !== null}
                onPick={(file) => void upload(file)}
              >
                {t("templates.upload")}
              </FileButton>
            </>
          ) : undefined
        }
      >
        <p className="mb-2 px-4 text-small text-text-3">
          {type === "STATIC"
            ? t("templates.descriptionStatic")
            : t("templates.descriptionDynamic")}{" "}
          {t("templates.kept")}
        </p>
        <DataTable
          label={t("templates.title")}
          data={rows}
          failure={loadFailure(versions, t)}
          columns={versionColumns}
          getRowId={(version) => version.id}
          placeholder={placeholderTemplate}
          actions={(version) => [
            [
              {
                label: t("templates.download"),
                icon: Download,
                inline: true,
                onSelect: () => download(version),
              },
              ...(canWrite && !version.active
                ? [
                    {
                      label: t("templates.activate"),
                      icon: Undo2,
                      inline: true,
                      onSelect: () => pending.open("activate", version),
                    },
                  ]
                : []),
            ],
            canWrite && !version.active ? [remove.itemFor(version)] : [],
          ]}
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
          onPick={(pack) => {
            const started = startImport(pack);
            // A file takes its time, which the note behind the dialog shows.
            return pack.from === "file" ? undefined : started;
          }}
        />
      ) : null}
      <ConfirmDialog
        open={pending.isOpen("activate")}
        onOpenChange={pending.onOpenChange}
        title={t("templates.activateTitle")}
        description={
          pending.target === undefined
            ? ""
            : t(
                overruledBy !== undefined
                  ? `templates.overruled.${overruledBy}.activate`
                  : type === "STATIC"
                    ? "templates.activateStatic"
                    : active !== undefined &&
                        pending.target.createdAt < active.createdAt
                      ? "templates.rollbackDescription"
                      : "templates.activateDescription",
                { version: nameOf(pending.target) },
              )
        }
        confirmLabel={t("templates.activate")}
        onConfirm={() =>
          pending.target === undefined ? undefined : activate(pending.target)
        }
      />
      {remove.dialog}
    </div>
  );
}
