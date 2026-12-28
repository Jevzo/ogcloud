import type { PlayerNoteView } from "@ogcloud/api-client";
import {
  getNoteListQueryKey,
  useNoteCreate,
  useNoteDelete,
  useNoteList,
} from "@ogcloud/api-client/react";
import { noteCreateBodyTextMax } from "@ogcloud/api-client/zod";
import {
  Button,
  Card,
  CheckedField,
  CheckedForm,
  ConfirmDialog,
  Loading,
  Textarea,
  useCheck,
  useToast,
} from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { X } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { UnsavedGuard } from "../../editing.tsx";
import {
  loadFailure,
  useConfirmFailure,
  useFailureToast,
} from "../../errors.ts";
import { LoadFailed } from "../../load-failed.tsx";
import { usePendingAction } from "../../pending-action.ts";
import { useCan } from "../../permissions.ts";
import { placeholderNote, placeholderRows } from "../../placeholders.ts";
import { useModeratorName } from "./punishment-look.tsx";

/** What the team wrote down about a player, which the player never sees (D-0363). */
export function PlayerNotes({
  uuid,
  enabled,
}: {
  uuid: string;
  enabled: boolean;
}) {
  const { t } = useTranslation("web");
  const client = useQueryClient();
  const toast = useToast();
  const keepOpen = useConfirmFailure();
  const canRead = useCan("moderation:read");
  const canWrite = useCan("moderation:write");
  const notes = useNoteList(uuid, {
    query: { enabled: enabled && canRead },
  });
  const reread = () =>
    client.invalidateQueries({ queryKey: getNoteListQueryKey(uuid) });
  const remove = useNoteDelete({ mutation: { onSettled: reread } });
  const pending = usePendingAction<"delete", PlayerNoteView>();
  if (!canRead) return null;
  const failure = loadFailure(notes, t);
  const loading = notes.isPending;
  const shown = notes.data?.data ?? placeholderRows(placeholderNote, 2);
  return (
    <Card title={t("notes.title")}>
      <div className="flex flex-col gap-4">
        {canWrite ? <NewNote uuid={uuid} onAdded={reread} /> : null}
        {failure !== undefined && loading ? (
          <LoadFailed failure={failure} />
        ) : shown.length === 0 ? (
          <p className="text-small text-text-3">{t("notes.none")}</p>
        ) : (
          <Loading when={loading}>
            <ul className="flex flex-col gap-3">
              {shown.map((note) => (
                <NoteItem
                  key={note.id}
                  note={note}
                  onDelete={
                    canWrite ? () => pending.open("delete", note) : undefined
                  }
                />
              ))}
            </ul>
          </Loading>
        )}
      </div>
      <ConfirmDialog
        open={pending.isOpen("delete")}
        onOpenChange={pending.onOpenChange}
        danger
        title={t("notes.delete.title")}
        description={t("notes.delete.description")}
        confirmLabel={t("notes.delete.action")}
        onConfirm={() =>
          pending.target === undefined
            ? undefined
            : remove
                .mutateAsync({ uuid, id: pending.target.id })
                .then(
                  () => toast({ message: t("notes.delete.done") }),
                  keepOpen,
                )
        }
      />
    </Card>
  );
}

function NewNote({
  uuid,
  onAdded,
}: {
  uuid: string;
  onAdded: () => Promise<void>;
}) {
  const { t } = useTranslation("web");
  const failed = useFailureToast();
  const create = useNoteCreate({ mutation: { onSettled: onAdded } });
  const [text, setText] = useState("");
  const check = useCheck(
    { text: text.trim() === "" ? t("notes.empty") : undefined },
    () =>
      create.mutate(
        { uuid, data: { text: text.trim() } },
        { onSuccess: () => setText(""), onError: failed },
      ),
  );
  return (
    <CheckedForm check={check} className="flex flex-col gap-2">
      <CheckedField name="text" label={t("notes.new")} hint={t("notes.hint")}>
        {(control) => (
          <Textarea
            {...control}
            maxLength={noteCreateBodyTextMax}
            value={text}
            onChange={(event) => setText(event.target.value)}
          />
        )}
      </CheckedField>
      <UnsavedGuard changes={text.trim() === "" ? 0 : 1} />
      <Button type="submit" className="self-end" loading={create.isPending}>
        {t("notes.add")}
      </Button>
    </CheckedForm>
  );
}

function NoteItem({
  note,
  onDelete,
}: {
  note: PlayerNoteView;
  onDelete: (() => void) | undefined;
}) {
  const { t } = useTranslation("web");
  const moderatorName = useModeratorName();
  return (
    <li className="flex items-start gap-2 border-border-subtle border-t pt-3">
      <div className="flex min-w-0 flex-1 flex-col items-start gap-0.5">
        <p data-skeleton="" className="whitespace-pre-wrap wrap-anywhere">
          {note.text}
        </p>
        <span className="text-meta text-text-3">
          <span data-skeleton="">{moderatorName(note.writtenBy)}</span>
          {", "}
          <Ago at={note.writtenAt} className="" />
        </span>
      </div>
      {onDelete === undefined ? null : (
        <Button kind="ghost" size="sm" icon={X} iconOnly onClick={onDelete}>
          {t("notes.delete.action")}
        </Button>
      )}
    </li>
  );
}
