import {
  getNoteListQueryKey,
  useNoteCreate,
  useNoteDelete,
  useNoteList,
} from "@ogcloud/api-client/react";
import { noteCreateBodyTextMax } from "@ogcloud/api-client/zod";
import { useQueryClient } from "@tanstack/react-query";
import { useTranslation } from "react-i18next";
import { loadFailure } from "../../errors.ts";
import { useCan, useMe } from "../../permissions.ts";
import { placeholderNote, placeholderRows } from "../../placeholders.ts";
import { TeamTexts } from "./team-texts.tsx";

interface PlayerNotesProps {
  uuid: string;
  enabled: boolean;
  /** Only shows what stands there, and nothing at all without notes: they are written on the player's own page. */
  readOnly?: boolean;
}

/** What the team wrote down about a player, which the player never sees (D-0363), so none about oneself. */
export function PlayerNotes({
  uuid,
  enabled,
  readOnly = false,
}: PlayerNotesProps) {
  const { t } = useTranslation("web");
  const client = useQueryClient();
  const isOwn = useMe().linkedPlayerUuid === uuid;
  const canRead = useCan("moderation:read") && !isOwn;
  const canWrite = useCan("moderation:write");
  const notes = useNoteList(uuid, {
    query: { enabled: enabled && canRead },
  });
  const reread = () =>
    client.invalidateQueries({ queryKey: getNoteListQueryKey(uuid) });
  const create = useNoteCreate({ mutation: { onSettled: reread } });
  const remove = useNoteDelete({ mutation: { onSettled: reread } });
  const texts = notes.data?.data;
  const failure = loadFailure(notes, t);
  const shown = texts === undefined ? failure !== undefined : texts.length > 0;
  if (!canRead || (readOnly && !shown)) return null;
  return (
    <TeamTexts
      area="notes"
      texts={texts ?? placeholderRows(placeholderNote, 2)}
      loading={texts === undefined}
      failure={failure}
      edit={
        canWrite && !readOnly
          ? {
              longest: noteCreateBodyTextMax,
              add: (text) => create.mutateAsync({ uuid, data: { text } }),
              remove: (id) => remove.mutateAsync({ uuid, id }),
            }
          : undefined
      }
    />
  );
}
