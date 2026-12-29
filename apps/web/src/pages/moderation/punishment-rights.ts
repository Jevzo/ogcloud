import { useMe } from "../../permissions.ts";
import { PUNISHMENT_KINDS, type PunishmentKind } from "./punishment-look.tsx";

const RIGHT: Record<PunishmentKind, string> = {
  MUTE: "punishments:mute",
  KICK: "punishments:kick",
  BAN: "punishments:ban",
};

/** What the signed-in user may do to players (D-0364). */
export function usePunishmentRights(): {
  /** The kinds they may give somebody who is [online] or not: only who is there can be kicked. */
  kindsFor: (player: { online: boolean }) => PunishmentKind[];
  /** Whether a reason and a length of their own are allowed, beside templates. */
  custom: boolean;
  lift: boolean;
} {
  const { permissions } = useMe();
  return {
    kindsFor: ({ online }) =>
      PUNISHMENT_KINDS.filter(
        (kind) =>
          permissions.includes(RIGHT[kind]) && (online || kind !== "KICK"),
      ),
    custom: permissions.includes("punishments:custom"),
    lift: permissions.includes("punishments:lift"),
  };
}
