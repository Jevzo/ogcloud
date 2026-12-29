import { usePunishmentCreate } from "@ogcloud/api-client/react";
import { punishmentCreateBodyCustomOneReasonMax } from "@ogcloud/api-client/zod";
import {
  ActionDialog,
  CheckedField,
  Input,
  useOnOpen,
  useToast,
} from "@ogcloud/ui";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useFailureToast } from "../../errors.ts";

interface KickDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  player: { uuid: string; name: string };
}

/** Disconnects a player for a reason, which stands in their history (D-0364); they can join again. */
export function KickDialog({ open, onOpenChange, player }: KickDialogProps) {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
  const punish = usePunishmentCreate();
  const [reason, setReason] = useState("");
  useOnOpen(open, () => setReason(""));

  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("players.kick.title", { name: player.name })}
      description={t("players.kick.description")}
      submitLabel={t("players.kick.submit")}
      problems={{
        reason: reason.trim() === "" ? t("forms.required") : undefined,
      }}
      busy={punish.isPending}
      kind="danger"
      onSubmit={() =>
        punish.mutate(
          {
            uuid: player.uuid,
            data: { custom: { kind: "KICK", reason: reason.trim() } },
          },
          {
            onSuccess: () => {
              toast({ message: t("players.kick.done", { name: player.name }) });
              onOpenChange(false);
            },
            onError: failed,
          },
        )
      }
    >
      <CheckedField
        name="reason"
        label={t("players.kick.reason")}
        hint={t("players.kick.reasonHint")}
      >
        {(control) => (
          <Input
            {...control}
            value={reason}
            maxLength={punishmentCreateBodyCustomOneReasonMax}
            onChange={(event) => setReason(event.target.value)}
          />
        )}
      </CheckedField>
    </ActionDialog>
  );
}
