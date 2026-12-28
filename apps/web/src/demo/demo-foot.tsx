import { useTranslation } from "react-i18next";
import { WEBSITE } from "./links.ts";

const PAGES = {
  imprint: `${WEBSITE}/imprint/`,
  privacy: `${WEBSITE}/privacy/`,
  thirdParty: "/third-party.txt",
} as const;

/** Who answers for the demo, as on the website and in the docs (D-0358). */
export function DemoFoot() {
  const { t } = useTranslation("web");
  return (
    <p className="flex gap-3 px-1.5 pb-2 text-meta text-text-3">
      {(["imprint", "privacy", "thirdParty"] as const).map((page) => (
        <a
          key={page}
          href={PAGES[page]}
          className="rounded-small underline-offset-2 hover:underline"
        >
          {t(`demo.${page}`)}
        </a>
      ))}
    </p>
  );
}
