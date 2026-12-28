import type { ModeratorView, PunishmentView } from "@ogcloud/api-client";
import { PunishmentViewKind } from "@ogcloud/api-client";
import { Badge, type Tone } from "@ogcloud/ui";
import {
  Ban,
  CircleCheck,
  CircleDashed,
  Clock,
  LogOut,
  type LucideIcon,
  MicOff,
} from "lucide-react";
import { useCallback } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { useFormat } from "../../format.ts";

export type PunishmentKind = PunishmentViewKind;
/** The kinds that last, which a kick does not. */
export type LastingKind = Exclude<PunishmentKind, "KICK">;

export const PUNISHMENT_KINDS = Object.values(PunishmentViewKind);
export const LASTING_KINDS: readonly LastingKind[] = ["BAN", "MUTE"];

export const KIND_LOOK: Record<
  PunishmentKind,
  { tone: Tone & ("neutral" | "warning" | "danger"); icon: LucideIcon }
> = {
  MUTE: { tone: "warning", icon: MicOff },
  KICK: { tone: "neutral", icon: LogOut },
  BAN: { tone: "danger", icon: Ban },
};

/** A kind's icon on its tint, for a list of events. */
export const KIND_TINT: Record<PunishmentKind, string> = {
  MUTE: "bg-warning-soft text-warning",
  KICK: "bg-surface-3 text-text-2",
  BAN: "bg-danger-soft text-danger",
};

/** The kind of a punishment or template, the same in every list and page. */
export function PunishmentKindBadge({ kind }: { kind: PunishmentKind }) {
  const { t } = useTranslation("web");
  return <Badge {...KIND_LOOK[kind]}>{t(`punishments.kind.${kind}`)}</Badge>;
}

/** Whether a mute or ban runs, was lifted or is over; a kick is nothing of it. */
export function PunishmentStateBadge({
  punishment: { kind, running, liftedAt },
}: {
  punishment: PunishmentView;
}) {
  const { t } = useTranslation("web");
  if (kind === "KICK") return null;
  if (running)
    return (
      <Badge tone="warning" icon={Clock}>
        {t("punishments.state.running")}
      </Badge>
    );
  return liftedAt == null ? (
    <Badge tone="neutral" icon={CircleDashed}>
      {t("punishments.state.over")}
    </Badge>
  ) : (
    <Badge tone="success" icon={CircleCheck}>
      {t("punishments.state.lifted")}
    </Badge>
  );
}

const SECOND_MS = 1_000;

/** How long it lasts from its beginning, in seconds; null for one that never ends. */
export function lengthOf({ issuedAt, endsAt }: PunishmentView): number | null {
  return endsAt == null
    ? null
    : Math.round((Date.parse(endsAt) - Date.parse(issuedAt)) / SECOND_MS);
}

/** What names a sentence in the catalog: one that never ends reads differently from one with a length. */
export function sentenceKey(
  kind: PunishmentKind,
  length: number | null,
): PunishmentKind | `${LastingKind}_EVER` {
  return kind === "KICK" || length !== null ? kind : `${kind}_EVER`;
}

/** A mute's or ban's length in words, "for ever" where it never ends. */
export function useLengthText(): (
  seconds: number | null | undefined,
) => string {
  const { t } = useTranslation("web");
  const format = useFormat();
  return useCallback(
    (seconds) =>
      seconds == null ? t("punishments.forEver") : format.duration(seconds),
    [t, format],
  );
}

/** Who punished or noted something; whoever was erased since has no name left. */
export function useModeratorName(): (moderator: ModeratorView) => string {
  const { t } = useTranslation("web");
  return useCallback(({ name }) => name ?? t("punishments.erased"), [t]);
}

/** When a punishment ends or ended; a dash for a kick. */
export function EndCell({ punishment }: { punishment: PunishmentView }) {
  const { t } = useTranslation("web");
  const { kind, running, endsAt, liftedAt } = punishment;
  if (kind === "KICK") return <span className="text-text-2">—</span>;
  if (running && endsAt == null) return t("punishments.never");
  return (
    <Ago at={liftedAt ?? endsAt} className={running ? "" : "text-text-2"} />
  );
}
