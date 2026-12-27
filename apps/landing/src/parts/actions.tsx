import { useTranslation } from "react-i18next";
import { discordUrl, installUrl } from "../site.ts";

const look =
  "inline-flex h-12 items-center rounded-control border px-5 text-action font-label transition-colors duration-150";

/** The two things a visitor can do next. */
export function Actions() {
  const { t } = useTranslation("landing");
  return (
    <div className="flex flex-wrap gap-3">
      <a
        href={installUrl}
        className={`${look} border-transparent bg-accent text-on-accent hover:bg-accent-hover`}
      >
        {t("actions.install")}
      </a>
      <a
        href={discordUrl}
        className={`${look} border-border-control bg-surface hover:bg-surface-2`}
      >
        {t("actions.discord")}
      </a>
    </div>
  );
}
