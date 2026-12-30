import type { PunishmentView } from "@ogcloud/api-client";
import { linkLook } from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { DetailRow } from "../../details.tsx";
import { PlayerLink } from "../../links.tsx";
import {
  type DrawerContent,
  RecordDrawer,
  type useOpened,
} from "../../record-drawer.tsx";
import type { usePunishmentActions } from "./punishment-actions.tsx";
import {
  EndCell,
  lengthOf,
  PunishmentKindBadge,
  PunishmentStateBadge,
  useLengthText,
  useModeratorName,
} from "./punishment-look.tsx";

interface Setting {
  /** Leaves out who it was, which the page itself says. */
  onPlayerPage?: boolean;
  /** The case whose page this is on, to which there is no way to lead. */
  onCasePage?: string | undefined;
}

/** One punishment in full, for the drawer beside its list. */
export function usePunishmentContent({
  onPlayerPage = false,
  onCasePage,
}: Setting = {}): (punishment: PunishmentView) => DrawerContent {
  const { t } = useTranslation("web");
  const lengthText = useLengthText();
  const moderatorName = useModeratorName();
  return (punishment) => {
    const { kind, step, playerName, playerUuid, liftedBy, caseId } = punishment;
    return {
      title: `#${punishment.number}`,
      badges: (
        <>
          <PunishmentKindBadge kind={kind} />
          <PunishmentStateBadge punishment={punishment} />
        </>
      ),
      facts: (
        <>
          {onPlayerPage ? null : (
            <DetailRow label={t("punishments.columns.player")}>
              {playerName == null ? (
                t("actors.erased")
              ) : (
                <PlayerLink uuid={playerUuid}>{playerName}</PlayerLink>
              )}
            </DetailRow>
          )}
          <DetailRow label={t("punishments.columns.reason")}>
            {punishment.reason}
          </DetailRow>
          {step == null ? null : (
            <DetailRow label={t("punishments.columns.step")}>
              {t("punishments.time", { count: step, ordinal: true })}
            </DetailRow>
          )}
          <DetailRow label={t("punishments.columns.by")}>
            {moderatorName(punishment.issuedBy)}
          </DetailRow>
          <DetailRow label={t("punishments.columns.at")}>
            <Ago at={punishment.issuedAt} className="" />
          </DetailRow>
          {kind === "KICK" ? null : (
            <>
              <DetailRow label={t("punishments.columns.length")}>
                {lengthText(lengthOf(punishment))}
              </DetailRow>
              <DetailRow
                label={t(
                  punishment.running
                    ? "punishments.columns.ends"
                    : "punishments.columns.ended",
                )}
              >
                <EndCell punishment={punishment} />
              </DetailRow>
            </>
          )}
          {caseId == null || caseId === onCasePage ? null : (
            <DetailRow label={t("punishments.columns.case")}>
              <Link
                to="/cases/$caseId"
                params={{ caseId }}
                className={linkLook}
              >
                {t("punishments.openCase")}
              </Link>
            </DetailRow>
          )}
          {liftedBy == null ? null : (
            <DetailRow label={t("punishments.columns.liftedBy")}>
              {moderatorName(liftedBy)}
            </DetailRow>
          )}
        </>
      ),
    };
  };
}

/** One punishment beside a card that lists them on its player's or its case's page. */
export function PunishmentDrawer({
  opened,
  actions,
  ...setting
}: Setting & {
  opened: ReturnType<typeof useOpened<PunishmentView>>;
  actions: ReturnType<typeof usePunishmentActions>;
}) {
  const contentOf = usePunishmentContent(setting);
  const { record, open, close } = opened;
  return record === null ? null : (
    <RecordDrawer
      open={open}
      onClose={close}
      actions={[actions.itemsFor(record)]}
      {...contentOf(record)}
    />
  );
}
