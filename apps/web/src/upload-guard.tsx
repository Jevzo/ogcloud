import { useTranslation } from "react-i18next";
import { LeaveGuard } from "./leave-guard.tsx";

/** Asks before leaving a page whose upload is still going out, since it ends with the page. */
export function UploadGuard({ when }: { when: () => boolean }) {
  const { t } = useTranslation("web");
  return (
    <LeaveGuard
      when={when}
      title={t("uploads.leaveTitle")}
      description={t("uploads.leaveDescription")}
      confirmLabel={t("uploads.leave")}
    />
  );
}
