import type { UserView } from "@ogcloud/api-client";
import { Badge } from "@ogcloud/ui";
import { UserRound } from "lucide-react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { DetailRow } from "../../details.tsx";
import { PlayerLink } from "../../links.tsx";
import { OnOffBadge } from "../../on-off-badge.tsx";
import { useMe } from "../../permissions.ts";

/** Whether the user may sign in; a disabled user's sign-ins ended when they were disabled. */
export function UserStatusBadge({ enabled }: { enabled: boolean }) {
  const { t } = useTranslation("web");
  return (
    <OnOffBadge on={enabled}>
      {t(enabled ? "users.status.enabled" : "users.status.disabled")}
    </OnOffBadge>
  );
}

/** Marks the reader's own account among the others. */
export function YouBadge({ user }: { user: UserView }) {
  const { t } = useTranslation("web");
  return user.id === useMe().id ? (
    <Badge tone="highlight" icon={UserRound}>
      {t("users.you")}
    </Badge>
  ) : null;
}

/** What stands beside the user's name, on their page and in their drawer. */
export function UserBadges({ user }: { user: UserView }) {
  return (
    <>
      <UserStatusBadge enabled={user.enabled} />
      <YouBadge user={user} />
    </>
  );
}

/** The player the user is linked to, whose page it leads to, or that there is none. */
export function LinkedPlayer({ user }: { user: UserView }) {
  const { t } = useTranslation("web");
  return user.linkedPlayerUuid == null ? (
    <span className="text-text-3">{t("users.notLinked")}</span>
  ) : (
    <PlayerLink uuid={user.linkedPlayerUuid}>
      {user.linkedPlayerName}
    </PlayerLink>
  );
}

/** Who the user is in game and when they were here last, on their page and in their drawer. */
export function UserPresence({ user }: { user: UserView }) {
  const { t } = useTranslation("web");
  return (
    <>
      <DetailRow label={t("users.columns.minecraft")}>
        <LinkedPlayer user={user} />
      </DetailRow>
      <DetailRow label={t("users.columns.lastLogin")}>
        <Ago at={user.lastLoginAt} className="" />
      </DetailRow>
    </>
  );
}
