import { createFileRoute, Link } from "@tanstack/react-router";
import { Trans, useTranslation } from "react-i18next";
import { Article, Passage } from "../parts/article.tsx";
import { TextLink } from "../parts/text-link.tsx";
import { privacyDocsUrl, publisher, siteUrl } from "../site.ts";
import { t } from "../texts.ts";

const CLOUDFLARE = "https://www.cloudflare.com/privacypolicy/";
const GITHUB =
  "https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement";
const AUTHORITY = "https://dsb.gv.at/";

const PASSAGES = [
  "visit",
  "reason",
  "browser",
  "mail",
  "links",
  "networks",
  "rights",
] as const;

export const Route = createFileRoute("/privacy")({
  head: () => ({
    meta: [{ title: t("privacy.pageTitle") }],
    links: [{ rel: "canonical", href: `${siteUrl}/privacy/` }],
  }),
  component: Privacy,
});

function Privacy() {
  const { t } = useTranslation("landing");
  return (
    <Article title={t("privacy.title")}>
      <p>
        <Trans
          t={t}
          i18nKey="privacy.lead"
          components={{
            imprint: <Link to="/imprint/" className="text-link" />,
          }}
        />
      </p>
      {PASSAGES.map((passage) => (
        <Passage key={passage} title={t(`privacy.${passage}.title`)}>
          <p>
            <Trans
              t={t}
              i18nKey={`privacy.${passage}.text`}
              values={{ email: publisher.email }}
              components={{
                cloudflare: <TextLink href={CLOUDFLARE} />,
                github: <TextLink href={GITHUB} />,
                docs: <TextLink href={privacyDocsUrl} />,
                mail: <TextLink href={`mailto:${publisher.email}`} />,
                authority: <TextLink href={AUTHORITY} />,
              }}
            />
          </p>
        </Passage>
      ))}
    </Article>
  );
}
