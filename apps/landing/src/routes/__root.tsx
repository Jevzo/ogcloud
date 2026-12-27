import { createLandingI18n } from "@ogcloud/i18n/landing";
import mascot from "@ogcloud/ui/mascot.png";
import {
  createRootRoute,
  HeadContent,
  Outlet,
  Scripts,
} from "@tanstack/react-router";
import { I18nextProvider } from "react-i18next";
import { Foot } from "../parts/foot.tsx";
import { Head } from "../parts/head.tsx";
import { siteUrl } from "../site.ts";
import styles from "../styles.css?url";

const texts = createLandingI18n();
const t = texts.getFixedT(null, "landing");

export const Route = createRootRoute({
  head: () => ({
    meta: [
      { charSet: "utf-8" },
      { name: "viewport", content: "width=device-width, initial-scale=1" },
      { title: t("title") },
      { name: "description", content: t("description") },
      { property: "og:title", content: t("title") },
      { property: "og:description", content: t("description") },
      { property: "og:type", content: "website" },
      { property: "og:image", content: `${siteUrl}/preview.png` },
      { property: "og:image:width", content: "1200" },
      { property: "og:image:height", content: "630" },
      { name: "twitter:card", content: "summary_large_image" },
      { name: "color-scheme", content: "light dark" },
    ],
    links: [
      { rel: "stylesheet", href: styles },
      { rel: "icon", type: "image/png", href: mascot },
    ],
  }),
  component: Root,
});

function Root() {
  return (
    <html lang="en">
      <head>
        <HeadContent />
      </head>
      <body>
        <I18nextProvider i18n={texts}>
          <Head />
          <main id="page" tabIndex={-1} className="outline-none">
            <Outlet />
          </main>
          <Foot />
        </I18nextProvider>
        <Scripts />
      </body>
    </html>
  );
}
