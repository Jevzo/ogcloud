import { ChatPreview, PreviewFrame, TagTextField } from "@ogcloud/ui";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionDialog, useOnOpen } from "../../action-dialog.tsx";
import { CheckedField } from "../../check.tsx";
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
  const problem = first === undefined ? undefined : textProblem(t, first);

  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={title}
      description={description}
      submitLabel={submitLabel}
      onSubmit={() => onKick(message)}
      problems={{
        message: message.trim() === "" ? t("forms.required") : problem,
      }}
      busy={busy}
      kind="danger"
    >
      <CheckedField
        name="message"
        label={t("players.kick.message")}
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
        <PreviewFrame label={t("players.kick.preview")}>
          <ChatPreview lines={[preview.data.rendering.modern]} />
        </PreviewFrame>
      )}
    </ActionDialog>
  );
}
