import type { PunishmentView } from "@ogcloud/api-client";
import { usePunishmentList } from "@ogcloud/api-client/react";
import { Badge, Button, Note } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";
import { useFormat } from "../../format.ts";
import { useCan } from "../../permissions.ts";
import { LIVE_REFRESH_MS } from "../../timing.ts";
import type { usePunishmentActions } from "./punishment-actions.tsx";
import { KIND_LOOK, LASTING_KINDS } from "./punishment-look.tsx";

/**
 * What holds a player back right now, for those who may see it: of each kind the one that ends last, as in game.
 * Nothing until it is known; whoever may not see it, or could not load it, gets an empty list.
 */
export function useStanding(
  uuid: string,
  enabled = true,
): PunishmentView[] | undefined {
  const canRead = useCan("moderation:read");
  const running = usePunishmentList(
    { playerUuid: uuid, running: true },
    {
      query: { enabled: enabled && canRead, refetchInterval: LIVE_REFRESH_MS },
    },
  );
  // Another try after a failure is not waited for.
  if (running.isLoading && running.failureCount === 0) return undefined;
  const all = running.data?.data.items ?? [];
  const end = ({ endsAt }: PunishmentView) =>
    endsAt == null ? Number.POSITIVE_INFINITY : Date.parse(endsAt);
  return LASTING_KINDS.flatMap((kind) =>
    all
      .filter((punishment) => punishment.kind === kind)
      .sort((a, b) => end(b) - end(a))
      .slice(0, 1),
  );
}

export function StandingBadges({
  standing = [],
}: {
  standing: readonly PunishmentView[] | undefined;
}) {
  const { t } = useTranslation("web");
  return standing.map(({ kind }) => (
    <Badge key={kind} {...KIND_LOOK[kind]}>
      {t(`punishments.standing.${kind}`)}
    </Badge>
  ));
}

/** Until when a player is banned or muted and why, with the way to end it early. */
export function StandingNotes({
  standing = [],
  actions,
}: {
  standing: readonly PunishmentView[] | undefined;
  actions: ReturnType<typeof usePunishmentActions>;
}) {
  const { t } = useTranslation("web");
  const format = useFormat();
  return standing.map((punishment) => {
    const { kind, reason, endsAt } = punishment;
    const items = actions.itemsFor(punishment);
    return (
      <Note
        key={kind}
        tone={kind === "BAN" ? "danger" : "warning"}
        icon={KIND_LOOK[kind].icon}
        action={
          items.length === 0 ? undefined : (
            <div className="flex gap-2">
              {items.map(({ label, icon, onSelect }) => (
                <Button key={label} size="sm" icon={icon} onClick={onSelect}>
                  {label}
                </Button>
              ))}
            </div>
          )
        }
      >
        <span className="font-label">
          {endsAt == null
            ? t(`punishments.stands.${kind}_EVER`)
            : t(`punishments.stands.${kind}`, {
                until: format.dateTime(new Date(endsAt)),
              })}
        </span>{" "}
        {t("punishments.standsFor", { reason })}
      </Note>
    );
  });
}
