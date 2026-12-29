import { useTranslation } from "react-i18next";
import { WEBSITE } from "./links.ts";

const PAGES = [
  { page: "imprint", href: `${WEBSITE}/imprint/` },
  { page: "privacy", href: `${WEBSITE}/privacy/` },
  { page: "thirdParty", href: "/third-party.txt" },
] as const;

/** Who answers for the demo, as on the website and in the docs (D-0358). */
export function DemoFoot() {
  const { t } = useTranslation("web");
  return (
    <p className="flex gap-3 px-1.5 pb-2 text-meta text-text-3">
      {PAGES.map(({ page, href }) => (
        <a
          key={page}
          href={href}
          className="rounded-small underline-offset-2 hover:underline"
        >
          {t(`demo.${page}`)}
        </a>
      ))}
    </p>
  );
}
