import { useSecondAccountList } from "@ogcloud/api-client/react";
import { Button, Card } from "@ogcloud/ui";
import { useNavigate } from "@tanstack/react-router";
import { User } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { loadFailure } from "../../errors.ts";
import { EventItem } from "../../event-item.tsx";
import { LoadFailed } from "../../load-failed.tsx";
import { useCan, useCanOpen } from "../../permissions.ts";
import { LIVE_REFRESH_MS } from "../../timing.ts";
import {
  KIND_LOOK,
  KIND_TINT,
  lengthOf,
  sentenceKey,
  useLengthText,
} from "./punishment-look.tsx";

const SHOWN = 6;

/** Who else joined from a player's address, where one of them is banned; without such a one there is no card (D-0365). */
export function SecondAccounts({
  uuid,
  enabled,
}: {
  uuid: string;
  enabled: boolean;
}) {
  const { t } = useTranslation("web");
  const navigate = useNavigate();
  const lengthText = useLengthText();
  const canRead = useCan("moderation:read");
  const canOpen = useCanOpen("/players");
  const [showsAll, setShowsAll] = useState(false);
  const list = useSecondAccountList(uuid, {
    query: { enabled: enabled && canRead, refetchInterval: LIVE_REFRESH_MS },
  });
  // Whoever is banned is why the card is there.
  const accounts = list.data?.data.toSorted(
    (one, other) => Number(other.ban != null) - Number(one.ban != null),
  );
  const failure = loadFailure(list, t);
  if (!canRead || (accounts?.length ?? 0) === 0) {
    return accounts === undefined && failure !== undefined ? (
      <Card title={t("secondAccounts.title")}>
        <LoadFailed failure={failure} />
      </Card>
    ) : null;
  }
  return (
    <Card title={t("secondAccounts.title")}>
      <div className="flex flex-col gap-2">
        <ol className="flex flex-col">
          {(showsAll ? accounts : accounts?.slice(0, SHOWN))?.map(
            ({ playerUuid, playerName, joinedAt, ban }) => {
              const length = ban == null ? null : lengthOf(ban);
              return (
                <EventItem
                  key={playerUuid}
                  icon={ban == null ? User : KIND_LOOK.BAN.icon}
                  tint={
                    ban == null ? "bg-surface-3 text-text-2" : KIND_TINT.BAN
                  }
                  title={playerName}
                  detail={
                    ban == null
                      ? t("secondAccounts.free")
                      : t(`punishments.history.${sentenceKey("BAN", length)}`, {
                          length: lengthText(length),
                          reason: ban.reason,
                        })
                  }
                  at={joinedAt}
                  {...(canOpen && {
                    onOpen: () =>
                      void navigate({
                        to: "/players/$playerId",
                        params: { playerId: playerUuid },
                      }),
                  })}
                />
              );
            },
          )}
        </ol>
        {!showsAll && (accounts?.length ?? 0) > SHOWN && (
          <Button
            kind="ghost"
            size="sm"
            className="self-start"
            onClick={() => setShowsAll(true)}
          >
            {t("secondAccounts.all", { count: accounts?.length })}
          </Button>
        )}
        <p className="text-small text-text-3">{t("secondAccounts.hint")}</p>
      </div>
    </Card>
  );
}
