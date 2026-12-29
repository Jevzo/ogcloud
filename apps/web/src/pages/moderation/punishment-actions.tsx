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
  useToast,
} from "@ogcloud/ui";
import { CalendarMinus, Undo2 } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useTranslation } from "react-i18next";
import { useConfirmFailure, useFailureToast } from "../../errors.ts";
import { useFormat } from "../../format.ts";
import { usePendingAction } from "../../pending-action.ts";
import type { LastingKind } from "./punishment-look.tsx";
import { useRereadPunishments } from "./punishment-queries.ts";
import { usePunishmentRights } from "./punishment-rights.ts";

type Action = "lift" | "shorten";
type Lasting = PunishmentView & { kind: LastingKind };
/** Stands in menus as well as on buttons, which need its icon. */
type PunishmentAction = MenuItem & Required<Pick<MenuItem, "icon">>;

function lasts(punishment: PunishmentView): punishment is Lasting {
  return punishment.kind !== "KICK";
}

/** Ending a mute or ban, at once or earlier than it would, for those who may (D-0364). */
export function usePunishmentActions(): {
  /** What can be done about it now: nothing once it is over, nor about a kick. */
  itemsFor: (punishment: PunishmentView) => PunishmentAction[];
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
              onSelect: () => pending.open("shorten", punishment),
            },
            {
              label: t(`punishments.lift.action.${punishment.kind}`),
              icon: Undo2,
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
  const toast = useToast();
  const keepOpen = useConfirmFailure();
  const lift = usePunishmentLift({
    mutation: { onSettled: useRereadPunishments() },
  });
  const { kind, playerUuid } = punishment;
  const name = nameOf(punishment);
  return (
    <ConfirmDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t(`punishments.lift.title.${kind}`, { name })}
      description={t(`punishments.lift.description.${kind}`)}
      confirmLabel={t(`punishments.lift.action.${kind}`)}
      onConfirm={() =>
        lift
          .mutateAsync({ uuid: playerUuid, data: { kind } })
          .then(
            () =>
              toast({ message: t(`punishments.lift.done.${kind}`, { name }) }),
            keepOpen,
          )
      }
    />
  );
}

function ShortenDialog({ open, onOpenChange, punishment }: DialogProps) {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
  const format = useFormat();
  const shorten = usePunishmentShorten({
    mutation: { onSettled: useRereadPunishments() },
  });
  const [end, setEnd] = useState<Date | null>(null);
  useOnOpen(open, () => setEnd(null));
  const { endsAt } = punishment;
  const problem =
    end === null
      ? t("forms.choose")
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
      busy={shorten.isPending}
      onSubmit={() =>
        end === null
          ? undefined
          : shorten.mutate(
              { id: punishment.id, data: { endsAt: end.toISOString() } },
              {
                onSuccess: () => {
                  toast({
                    message: t("punishments.shorten.done", {
                      at: format.dateTime(end),
                    }),
                  });
                  onOpenChange(false);
                },
                onError: failed,
              },
            )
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
          />
        )}
      </CheckedField>
    </ActionDialog>
  );
}
