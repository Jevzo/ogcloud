import { createFileRoute } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { Article, Passage } from "../parts/article.tsx";
import { TextLink } from "../parts/text-link.tsx";
import { publisher, siteUrl } from "../site.ts";
import { t } from "../texts.ts";

export const Route = createFileRoute("/imprint")({
  head: () => ({
    meta: [{ title: t("imprint.pageTitle") }],
    links: [{ rel: "canonical", href: `${siteUrl}/imprint/` }],
  }),
  component: Imprint,
});

function Imprint() {
  const { t } = useTranslation("landing");
  return (
    <Article title={t("imprint.title")}>
      <div>
        <p>{t("imprint.lead")}</p>
        <address className="mt-3 not-italic">
          {publisher.name}
          <br />
          {publisher.street}
          <br />
          {publisher.town}
          <br />
          {t("imprint.country")}
        </address>
        <dl className="mt-3 grid grid-cols-[auto_1fr] gap-x-4">
          <dt>{t("imprint.email")}</dt>
          <dd>
            <TextLink href={`mailto:${publisher.email}`}>
              {publisher.email}
            </TextLink>
          </dd>
          <dt>{t("imprint.phone")}</dt>
          <dd>{t("imprint.phoneOnRequest")}</dd>
        </dl>
      </div>
      <Passage title={t("imprint.purposeTitle")}>
        <p>{t("imprint.purpose")}</p>
      </Passage>
    </Article>
  );
}
