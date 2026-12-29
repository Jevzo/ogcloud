import type { PunishmentView } from "@ogcloud/api-client";
import { Button, Drawer } from "@ogcloud/ui";
import { Link, useNavigate } from "@tanstack/react-router";
import { ArrowUpRight } from "lucide-react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { RECORD_LINK } from "../../columns.tsx";
import { DetailRow, Details } from "../../details.tsx";
import { useHeld } from "../../held.ts";
import { useCanOpen } from "../../permissions.ts";
import type { usePunishmentActions } from "./punishment-actions.tsx";
import {
  EndCell,
  lengthOf,
  PunishmentKindBadge,
  PunishmentStateBadge,
  useLengthText,
  useModeratorName,
} from "./punishment-look.tsx";

/** One punishment in full beside its list, with what can still be done about it. */
export function PunishmentDrawer({
  punishment: current,
  onClose,
  actions,
  onPlayerPage = false,
  onCasePage,
}: {
  punishment: PunishmentView | null;
  onClose: () => void;
  actions: ReturnType<typeof usePunishmentActions>;
  /** Leaves out who it was and the way to them, which the page itself says. */
  onPlayerPage?: boolean;
  /** The case whose page this is on, to which there is no way to lead. */
  onCasePage?: string | undefined;
}) {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const canOpenPlayers = useCanOpen("/players");
  const lengthText = useLengthText();
  const moderatorName = useModeratorName();
  // The drawer slides out still showing what it showed.
  const punishment = useHeld(current);
  if (punishment === null) return null;
  const { kind, step, playerName, playerUuid, liftedBy, caseId } = punishment;
  const items = actions.itemsFor(punishment);
  const leadsToPlayer = !onPlayerPage && canOpenPlayers && playerName != null;
  return (
    <Drawer
      open={current !== null}
      onOpenChange={(open) => (open ? undefined : onClose())}
      title={`#${punishment.number}`}
      badges={
        <>
          <PunishmentKindBadge kind={kind} />
          <PunishmentStateBadge punishment={punishment} />
        </>
      }
      {...(items.length === 0 && !leadsToPlayer
        ? {}
        : {
            footer: (
              <>
                {items.map(({ label, icon, onSelect }) => (
                  <Button
                    key={label}
                    icon={icon}
                    onClick={() => {
                      // The drawer closes first, so the action's dialog is the only layer on top.
                      onClose();
                      onSelect();
                    }}
                  >
                    {label}
                  </Button>
                ))}
                {leadsToPlayer ? (
                  <Button
                    kind="primary"
                    icon={ArrowUpRight}
                    onClick={() =>
                      void navigate({
                        to: "/players/$playerId",
                        params: { playerId: playerUuid },
                      })
                    }
                  >
                    {t("punishments.openPlayer")}
                  </Button>
                ) : null}
              </>
            ),
          })}
    >
      <Details>
        {onPlayerPage ? null : (
          <DetailRow label={t("punishments.columns.player")}>
            {playerName ?? t("punishments.erased")}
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
              className={RECORD_LINK}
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
      </Details>
    </Drawer>
  );
}
