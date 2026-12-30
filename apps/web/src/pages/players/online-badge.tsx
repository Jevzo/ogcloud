import { useTranslation } from "react-i18next";
import { OnOffBadge } from "../../on-off-badge.tsx";

/** Whether a player is on the network now. */
export function OnlineBadge({ online }: { online: boolean }) {
  const { t } = useTranslation("web");
  return (
    <OnOffBadge on={online}>
      {t(online ? "players.detail.onlineNow" : "players.detail.offline")}
    </OnOffBadge>
  );
}
