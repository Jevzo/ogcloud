import { useTranslation } from "react-i18next";
import round from "../../../../docs/examples/src/main/java/com/example/Round.java?raw";
import { sdkUrl } from "../site.ts";
import { region } from "../snippet.ts";

export function Plugins() {
  const { t } = useTranslation("landing");
  return (
    <section className="wide part grid items-center gap-x-14 gap-y-8 lg:grid-cols-2">
      <div>
        <h2 className="text-section">{t("plugins.title")}</h2>
        <p className="mt-3 max-w-prose text-text-2">{t("plugins.lead")}</p>
        <p className="mt-3 max-w-prose text-text-2">{t("plugins.sdk")}</p>
        <a href={sdkUrl} className="mt-4 inline-block text-link">
          {t("plugins.link")}
        </a>
      </div>
      <pre className="overflow-x-auto rounded-card border border-border bg-surface p-5 font-mono text-[0.9375rem] leading-relaxed">
        <code>
          {region(round, "round").map((line, index) => (
            <span
              key={index}
              className={
                line.trimStart().startsWith("//") ? "text-text-3" : undefined
              }
            >
              {line}
              {"\n"}
            </span>
          ))}
        </code>
      </pre>
    </section>
  );
}
