import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { progressUrl } from "../site.ts";

export function Standing() {
  const { t } = useTranslation("landing");
  return (
    <section className="wide part">
      <h2 className="text-section">{t("standing.title")}</h2>
      <p className="mt-3 max-w-prose text-text-2">{t("standing.lead")}</p>
      <div className="mt-7 grid gap-x-14 gap-y-7 lg:grid-cols-2">
        <Points title={t("standing.doneTitle")}>
          <li>{t("standing.done.core")}</li>
          <li>{t("standing.done.web")}</li>
          <li>{t("standing.done.mods")}</li>
        </Points>
        <Points title={t("standing.openTitle")}>
          <li>{t("standing.open.bedrock")}</li>
          <li>{t("standing.open.cluster")}</li>
          <li>{t("standing.open.version")}</li>
        </Points>
      </div>
      <a href={progressUrl} className="mt-5 inline-block text-link">
        {t("standing.link")}
      </a>
    </section>
  );
}

function Points({ title, children }: { title: string; children: ReactNode }) {
  return (
    <div>
      <h3 className="text-subhead font-bold">{title}</h3>
      <ul className="mt-2 grid max-w-prose list-disc gap-1.5 pl-5 text-text-2">
        {children}
      </ul>
    </div>
  );
}
