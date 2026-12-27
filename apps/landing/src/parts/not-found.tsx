import { Link } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";

export function NotFound() {
  const { t } = useTranslation("landing");
  return (
    <div className="wide part pb-24">
      <h1 className="text-section">{t("missing.title")}</h1>
      <p className="mt-3 text-text-2">
        {t("missing.text")}{" "}
        <Link to="/" className="text-link">
          {t("missing.home")}
        </Link>
      </p>
    </div>
  );
}
