import { useTranslation } from "react-i18next";

const FACTS = ["java", "bedrock", "servers", "modpacks", "worlds"] as const;

export function Runs() {
  const { t } = useTranslation("landing");
  return (
    <section className="wide part">
      <h2 className="text-section">{t("runs.title")}</h2>
      <dl className="mt-7 border-border border-t">
        {FACTS.map((fact) => (
          <div
            key={fact}
            className="grid gap-x-8 border-border border-b py-4 sm:grid-cols-[14rem_1fr]"
          >
            <dt className="font-bold">{t(`runs.${fact}.term`)}</dt>
            <dd className="text-text-2">{t(`runs.${fact}.text`)}</dd>
          </div>
        ))}
      </dl>
    </section>
  );
}
