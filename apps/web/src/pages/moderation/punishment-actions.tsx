import type { PunishmentView } from "@ogcloud/api-client";
import {
  usePunishmentLift,
  usePunishmentShorten,
} from "@ogcloud/api-client/react";
import {
  ActionDialog,
  CheckedField,
  ConfirmDialog,
  DateTimePicker,
  type MenuItem,
  useOnOpen,
} from "@ogcloud/ui";
import { CalendarMinus, Undo2 } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";
import { useSend } from "../../errors.ts";
import { useFormat } from "../../format.ts";
import { usePendingAction } from "../../pending-action.ts";
import type { LastingKind } from "./punishment-look.tsx";
import { useRereadPunishments } from "./punishment-queries.ts";
import { usePunishmentRights } from "./punishment-rights.ts";

type Action = "lift" | "shorten";
type Lasting = PunishmentView & { kind: LastingKind };

function lasts(punishment: PunishmentView): punishment is Lasting {
  return punishment.kind !== "KICK";
}

/** Ending a mute or ban, at once or earlier than it would, for those who may (D-0364). */
export function usePunishmentActions(): {
  /** What can be done about it now: nothing once it is over, nor about a kick. */
  itemsFor: (punishment: PunishmentView) => MenuItem[];
  dialogs: ReactNode;
} {
  const { t } = useTranslation("web");
  const { mayEnd } = usePunishmentRights();
  const pending = usePendingAction<Action, Lasting>();
  const { target } = pending;
  return {
    itemsFor: (punishment) =>
      punishment.running && lasts(punishment) && mayEnd(punishment)
        ? [
            {
              label: t("punishments.shorten.action"),
              icon: CalendarMinus,
              inline: true,
              onSelect: () => pending.open("shorten", punishment),
            },
            {
              label: t(`punishments.lift.action.${punishment.kind}`),
              icon: Undo2,
              inline: true,
              onSelect: () => pending.open("lift", punishment),
            },
          ]
        : [],
    dialogs:
      target === undefined ? null : (
        <>
          <ShortenDialog
            open={pending.isOpen("shorten")}
            onOpenChange={pending.onOpenChange}
            punishment={target}
          />
          <LiftDialog
            open={pending.isOpen("lift")}
            onOpenChange={pending.onOpenChange}
            punishment={target}
          />
        </>
      ),
  };
}

interface DialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  punishment: Lasting;
}

/** Whom it concerns, or their number where they were erased since. */
const nameOf = ({ playerName, number }: PunishmentView) =>
  playerName ?? `#${number}`;

function LiftDialog({ open, onOpenChange, punishment }: DialogProps) {
  const { t } = useTranslation("web");
  const lift = usePunishmentLift({
    mutation: { onSettled: useRereadPunishments() },
  });
  const { kind, playerUuid } = punishment;
  const name = nameOf(punishment);
  const send = useSend(lift.mutateAsync, {
    record: () => name,
    done: t(`punishments.lift.done.${kind}`, { name }),
  });
  return (
    <ConfirmDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t(`punishments.lift.title.${kind}`, { name })}
      description={t(`punishments.lift.description.${kind}`)}
      confirmLabel={t(`punishments.lift.action.${kind}`)}
      onConfirm={() => send({ uuid: playerUuid, data: { kind } })}
    />
  );
}

function ShortenDialog({ open, onOpenChange, punishment }: DialogProps) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const shorten = usePunishmentShorten({
    mutation: { onSettled: useRereadPunishments() },
  });
  const send = useSend(shorten.mutateAsync, {
    record: () => nameOf(punishment),
    done: ({ data }) =>
      t("punishments.shorten.done", {
        at: data.endsAt == null ? "" : format.dateTime(new Date(data.endsAt)),
      }),
  });
  const [end, setEnd] = useState<Date | null>(null);
  useOnOpen(open, () => setEnd(null));
  const { endsAt } = punishment;
  const problem =
    end === null
      ? t("actions.choose")
      : endsAt != null && end >= new Date(endsAt)
        ? t("punishments.shorten.longer")
        : undefined;
  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t(`punishments.shorten.title.${punishment.kind}`, {
        name: nameOf(punishment),
      })}
      description={
        endsAt == null
          ? t("punishments.shorten.never")
          : t("punishments.shorten.now", {
              at: format.dateTime(new Date(endsAt)),
            })
      }
      submitLabel={t("punishments.shorten.action")}
      problems={{ end: problem }}
      onSubmit={() =>
        end === null
          ? undefined
          : send({ id: punishment.id, data: { endsAt: end.toISOString() } })
      }
    >
      <CheckedField
        name="end"
        label={t("punishments.shorten.end")}
        error={end === null ? undefined : problem}
      >
        {(control) => (
          <DateTimePicker
            {...control}
            value={end}
            onChange={setEnd}
            now={new Date()}
            before={endsAt == null ? undefined : new Date(endsAt)}
          />
        )}
      </CheckedField>
    </ActionDialog>
  );
}
