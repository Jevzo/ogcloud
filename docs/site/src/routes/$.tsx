import { createFileRoute, notFound } from "@tanstack/react-router";
import {
  DocsBody,
  DocsDescription,
  DocsPage,
  DocsTitle,
} from "fumadocs-ui/layouts/notebook/page";
import mdxComponents from "fumadocs-ui/mdx";
import { Suspense, use } from "react";
import { Picture } from "../components/picture.tsx";
import { SiteNote } from "../components/site-note.tsx";
import { siteName, siteUrl } from "../site.ts";
import type { PageEntry } from "../site-index.ts";
import { texts } from "../source.ts";

const components = { ...mdxComponents, Picture };

export const Route = createFileRoute("/$")({
  loader: async ({ params, parentMatchPromise }) => {
    const { loaderData: site } = await parentMatchPromise;
    const url = `/${params._splat?.replace(/\/$/, "") ?? ""}`;
    const page = site?.pages.find((page) => page.url === url);
    if (!page) throw notFound();
    await texts.getPage(page.path)?.preload();
    return page;
  },
  head: ({ loaderData: page }) =>
    page
      ? {
          meta: [
            { title: `${page.title} · ${siteName}` },
            { name: "description", content: page.description },
            { property: "og:title", content: page.title },
            { property: "og:description", content: page.description },
          ],
          links: [{ rel: "canonical", href: new URL(page.url, siteUrl).href }],
        }
      : {},
  component: Page,
});

function Page() {
  const page = Route.useLoaderData();
  return (
    <Suspense>
      <Text {...page} />
    </Suspense>
  );
}

function Text({ path, title, description }: PageEntry) {
  const text = texts.getPage(path);
  if (!text) throw new Error(`no text for ${path}`);
  const { toc } = use(text.load());
  const Body = text.body;
  return (
    <DocsPage toc={toc} footer={{ children: <SiteNote /> }}>
      <DocsTitle>{title}</DocsTitle>
      <DocsDescription>{description}</DocsDescription>
      <DocsBody>
        <Body components={components} />
      </DocsBody>
    </DocsPage>
  );
}
