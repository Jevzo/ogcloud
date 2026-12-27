import { useTranslation } from "react-i18next";
import { Actions } from "./actions.tsx";

export function End() {
  const { t } = useTranslation("landing");
  return (
    <section className="wide part pb-24">
      <h2 className="text-section">{t("end.title")}</h2>
      <p className="mt-3 mb-6 text-text-2">{t("end.lead")}</p>
      <Actions />
    </section>
  );
}
