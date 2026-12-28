import { useTranslation } from "react-i18next";
import overviewDark from "../../../../docs/images/dashboard-overview-dark.png";
import overviewLight from "../../../../docs/images/dashboard-overview-light.png";
import rankDark from "../../../../docs/images/dashboard-rank-dark.png";
import rankLight from "../../../../docs/images/dashboard-rank-light.png";
import { demoUrl } from "../site.ts";
import { ActionLink } from "./actions.tsx";
import { Picture } from "./picture.tsx";

export function Dashboard() {
  const { t } = useTranslation("landing");
  return (
    <section className="wide part">
      <h2 className="text-section">{t("dashboard.title")}</h2>
      <div className="mt-3 flex flex-wrap items-end justify-between gap-x-14 gap-y-5">
        <p className="max-w-prose text-text-2">{t("dashboard.lead")}</p>
        <ActionLink href={demoUrl} kind="secondary">
          {t("actions.demo")}
        </ActionLink>
      </div>
      <div className="mt-8">
        <Picture
          light={overviewLight}
          dark={overviewDark}
          alt={t("dashboard.overview")}
        />
      </div>
      <div className="mt-12 grid items-center gap-x-14 gap-y-8 lg:grid-cols-[2fr_3fr]">
        <dl className="grid gap-7">
          {(["preview", "team", "game"] as const).map((fact) => (
            <div key={fact}>
              <dt className="text-subhead font-bold">
                {t(`dashboard.${fact}Title`)}
              </dt>
              <dd className="mt-1 max-w-prose text-text-2">
                {t(`dashboard.${fact}`)}
              </dd>
            </div>
          ))}
        </dl>
        <Picture light={rankLight} dark={rankDark} alt={t("dashboard.look")} />
      </div>
    </section>
  );
}
