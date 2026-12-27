import type { ReactNode } from "react";
import { Trans, useTranslation } from "react-i18next";
import { installUrl, licenceUrl } from "../site.ts";

/** A link in a sentence of the catalog, which brings its text. */
function TextLink({ href, children }: { href: string; children?: ReactNode }) {
  return (
    <a href={href} className="text-link">
      {children}
    </a>
  );
}

export function Terms() {
  const { t } = useTranslation("landing");
  return (
    <section className="wide part grid gap-x-14 gap-y-10 lg:grid-cols-2">
      <div>
        <h2 className="text-section">{t("terms.costTitle")}</h2>
        <p className="mt-3 max-w-prose text-text-2">
          <Trans
            t={t}
            i18nKey="terms.cost"
            components={{ licence: <TextLink href={licenceUrl} /> }}
          />
        </p>
      </div>
      <div>
        <h2 className="text-section">{t("terms.needTitle")}</h2>
        <ul className="mt-3 grid max-w-prose gap-2 text-text-2">
          <li>{t("terms.need.server")}</li>
          <li>{t("terms.need.domain")}</li>
          <li>
            <Trans
              t={t}
              i18nKey="terms.need.shell"
              components={{ guide: <TextLink href={installUrl} /> }}
            />
          </li>
        </ul>
      </div>
    </section>
  );
}
