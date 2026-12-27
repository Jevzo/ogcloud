import mascot from "@ogcloud/ui/mascot.png";
import { Link } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { discordUrl, docsUrl, repositoryUrl } from "../site.ts";

export function Head() {
  const { t } = useTranslation("landing");
  return (
    <header className="wide flex items-center gap-4 py-5">
      <a
        href="#page"
        className="sr-only focus:not-sr-only focus:absolute focus:z-10 focus:rounded-control focus:bg-surface focus:px-3 focus:py-2"
      >
        {t("nav.skip")}
      </a>
      <Link
        to="/"
        className="flex items-center gap-2 text-subhead font-bold sm:gap-2.5 sm:text-wordmark-large"
        aria-label={t("nav.home")}
      >
        <img src={mascot} alt="" width="48" height="48" />
        OgCloud
      </Link>
      <nav className="ml-auto flex gap-4 font-label sm:gap-7">
        <a href={docsUrl} className="py-2 hover:text-accent">
          {t("nav.docs")}
        </a>
        {/* A phone has room for two; the foot has them all. */}
        <a
          href={repositoryUrl}
          className="hidden py-2 hover:text-accent sm:block"
        >
          {t("nav.github")}
        </a>
        <a href={discordUrl} className="py-2 hover:text-accent">
          {t("nav.discord")}
        </a>
      </nav>
    </header>
  );
}
