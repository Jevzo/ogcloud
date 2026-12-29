import { Link } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import {
  changelogUrl,
  discordUrl,
  docsUrl,
  licenceUrl,
  repositoryUrl,
} from "../site.ts";

export function Foot() {
  const { t } = useTranslation("landing");
  return (
    <footer className="border-border border-t bg-sunken">
      <div className="wide flex flex-wrap items-baseline justify-between gap-x-10 gap-y-4 py-8 text-note">
        <nav
          aria-label={t("foot.label")}
          className="flex flex-wrap gap-x-6 gap-y-2"
        >
          <a href={docsUrl}>{t("nav.docs")}</a>
          <a href={repositoryUrl}>{t("nav.github")}</a>
          <a href={discordUrl}>{t("nav.discord")}</a>
          <a href={changelogUrl}>{t("foot.changelog")}</a>
          <a href={licenceUrl}>{t("foot.licence")}</a>
          <a href="/third-party.txt">{t("foot.thirdParty")}</a>
          <Link to="/imprint/">{t("foot.imprint")}</Link>
          <Link to="/privacy/">{t("foot.privacy")}</Link>
        </nav>
        <p className="text-text-3">{t("foot.note")}</p>
      </div>
    </footer>
  );
}
