import { usePunishmentList } from "@ogcloud/api-client/react";
import { Link } from "@tanstack/react-router";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { loadFailure } from "../../errors.ts";
import { ALL_LINK, EventItem, EventsCard } from "../../event-item.tsx";
import { useCan } from "../../permissions.ts";
import { LIVE_REFRESH_MS } from "../../timing.ts";
import type { usePunishmentActions } from "./punishment-actions.tsx";
import { PunishmentDrawer } from "./punishment-drawer.tsx";
import {
  KIND_LOOK,
  KIND_TINT,
  lengthOf,
  sentenceKey,
  useLengthText,
  useModeratorName,
} from "./punishment-look.tsx";

const SHOWN = 6;

/** What a player was punished for, the newest first; each opens in full beside the page. */
export function PlayerHistory({
  uuid,
  name,
  enabled,
  actions,
  caseId: ownCase,
}: {
  uuid: string;
  name: string;
  enabled: boolean;
  actions: ReturnType<typeof usePunishmentActions>;
  /** The case whose page this is on: what was given for it says so. */
  caseId?: string;
}) {
  const { t } = useTranslation("web");
  const lengthText = useLengthText();
  const moderatorName = useModeratorName();
  const canRead = useCan("moderation:read");
  const history = usePunishmentList(
    { playerUuid: uuid, limit: SHOWN },
    {
      query: { enabled: enabled && canRead, refetchInterval: LIVE_REFRESH_MS },
    },
  );
  const [opened, setOpened] = useState<string | null>(null);
  if (!canRead) return null;
  const punishments = history.data?.data.items ?? [];
  return (
    <>
      <EventsCard
        title={t("nav.punishments")}
        empty={t("punishments.none")}
        all={
          history.data?.data.nextCursor == null ? null : (
            <Link to="/punishments" search={{ name }} className={ALL_LINK}>
              {t("punishments.all")}
            </Link>
          )
        }
        loading={history.isPending}
        failure={loadFailure(history, t)}
      >
        {punishments.map((punishment) => {
          const { id, kind, reason, issuedBy, issuedAt, liftedAt, caseId } =
            punishment;
          const forThis = ownCase !== undefined && caseId === ownCase;
          const length = lengthOf(punishment);
          return (
            <EventItem
              key={id}
              icon={KIND_LOOK[kind].icon}
              tint={KIND_TINT[kind]}
              title={t(`punishments.history.${sentenceKey(kind, length)}`, {
                length: lengthText(length),
                reason,
              })}
              detail={t(
                liftedAt != null
                  ? "punishments.history.lifted"
                  : forThis
                    ? "punishments.history.forThis"
                    : "punishments.history.by",
                { name: moderatorName(issuedBy) },
              )}
              at={issuedAt}
              onOpen={() => setOpened(id)}
            />
          );
        })}
      </EventsCard>
      <PunishmentDrawer
        punishment={punishments.find(({ id }) => id === opened) ?? null}
        onClose={() => setOpened(null)}
        actions={actions}
        onPlayerPage
        onCasePage={ownCase}
      />
    </>
  );
}
