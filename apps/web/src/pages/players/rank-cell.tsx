import { Trans, useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { RankPrefixChip } from "../permissions/rank-look.tsx";

/** A player's rank as its chat prefix shows in game, with when it ends, muted (D-0231). */
export function RankCell({
  groupId,
  expiresAt,
}: {
  groupId: string;
  expiresAt?: string | null | undefined;
}) {
  const { t } = useTranslation("web");
  return (
    <span className="inline-flex items-center gap-2">
      <RankPrefixChip id={groupId} />
      {expiresAt == null ? null : (
        <span className="text-meta text-text-3">
          <Trans
            t={t}
            i18nKey="players.ends"
            components={{ ago: <Ago at={expiresAt} className="" /> }}
          />
        </span>
      )}
    </span>
  );
}
