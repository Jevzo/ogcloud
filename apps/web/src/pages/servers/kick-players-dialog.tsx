import { useServerTransferAll } from "@ogcloud/api-client/react";
import {
  ActionDialog,
  CheckedField,
  DisconnectPreview,
  PreviewFrame,
  TagTextField,
  useOnOpen,
} from "@ogcloud/ui";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { textProblem, useTextPreview } from "../../texts.ts";

interface KickPlayersDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  server: { id: string; name: string };
}

/** Disconnects everyone on a server with a message in the tag format (D-0206); they can join again. */
export function KickPlayersDialog({
  open,
  onOpenChange,
  server,
}: KickPlayersDialogProps) {
  const { t } = useTranslation("web");
  const [message, setMessage] = useState("");
  useOnOpen(open, () => setMessage(""));
  const kick = useSend(useServerTransferAll().mutateAsync, {
    done: t("servers.kick.done", { name: server.name }),
  });
  const preview = useTextPreview("KICK_MESSAGE", message);
  const problems = preview.data?.errors ?? [];
  const first = problems[0];
  const problem = first === undefined ? undefined : textProblem(t, first);

  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("servers.kick.title", { name: server.name })}
      description={t("servers.kick.description")}
      submitLabel={t("servers.kick.submit")}
      onSubmit={() => kick({ id: server.id, data: { kickMessage: message } })}
      problems={{
        message: message.trim() === "" ? t("forms.required") : problem,
      }}
      kind="danger"
    >
      <CheckedField
        name="message"
        label={t("servers.kick.message")}
        error={problem}
      >
        {(control) => (
          <TagTextField
            {...control}
            value={message}
            onChange={setMessage}
            problems={problems}
            placeholders={preview.data?.placeholders ?? []}
            recentColours={[]}
          />
        )}
      </CheckedField>
      {preview.data?.rendering == null || message === "" ? null : (
        <PreviewFrame label={t("servers.kick.preview")}>
          <DisconnectPreview spans={preview.data.rendering.modern} />
        </PreviewFrame>
      )}
    </ActionDialog>
  );
}
