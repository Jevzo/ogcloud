import { ChatPreview, Field, PreviewFrame, TagTextField } from "@ogcloud/ui";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionDialog, useOnOpen } from "../../action-dialog.tsx";
import { textProblem, useTextPreview } from "../../texts.ts";

interface KickMessageDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  description: string;
  submitLabel: string;
  busy: boolean;
  onKick: (message: string) => void;
}

/** Asks for the message, in the tag format (D-0206), that one player or everyone on a server is kicked with. */
export function KickMessageDialog({
  open,
  onOpenChange,
  title,
  description,
  submitLabel,
  busy,
  onKick,
}: KickMessageDialogProps) {
  const { t } = useTranslation("web");
  const [message, setMessage] = useState("");
  useOnOpen(open, () => {
    setMessage("");
  });
  const preview = useTextPreview("KICK_MESSAGE", message);
  const problems = preview.data?.errors ?? [];
  const first = problems[0];

  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={title}
      description={description}
      submitLabel={submitLabel}
      onSubmit={() => onKick(message)}
      disabled={message.trim() === "" || problems.length > 0}
      busy={busy}
      kind="danger"
    >
      <Field
        label={t("players.kick.message")}
        error={first === undefined ? undefined : textProblem(t, first)}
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
      </Field>
      {preview.data?.rendering == null || message === "" ? null : (
        <PreviewFrame label={t("players.kick.preview")}>
          <ChatPreview lines={[preview.data.rendering.modern]} />
        </PreviewFrame>
      )}
    </ActionDialog>
  );
}
