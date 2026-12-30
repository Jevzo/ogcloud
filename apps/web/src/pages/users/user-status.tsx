import { useTranslation } from "react-i18next";
import { OnOffBadge } from "../../on-off-badge.tsx";

/** Whether the user may sign in; a disabled user's logins ended when they were disabled. */
export function UserStatusBadge({ enabled }: { enabled: boolean }) {
  const { t } = useTranslation("web");
  return (
    <OnOffBadge on={enabled}>
      {t(enabled ? "users.status.enabled" : "users.status.disabled")}
    </OnOffBadge>
  );
}
