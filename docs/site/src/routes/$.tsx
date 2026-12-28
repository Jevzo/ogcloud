import { createFileRoute, notFound } from "@tanstack/react-router";
import {
  DocsBody,
  DocsDescription,
  DocsPage,
  DocsTitle,
} from "fumadocs-ui/layouts/notebook/page";
import mdxComponents from "fumadocs-ui/mdx";
import { Suspense, use } from "react";
import { apiPages, loadContract } from "../api/contract.ts";
import { Picture } from "../components/picture.tsx";
import { SiteNote } from "../components/site-note.tsx";
import { once } from "../once.ts";
import { siteName, siteUrl } from "../site.ts";
import type { PageEntry } from "../site-index.ts";
import { texts } from "../texts.ts";

const components = { ...mdxComponents, Picture };

/** On the API's pages alone, as the others need none of it. */
const loadReference = once(() => import("../components/api-reference.tsx"));

export const Route = createFileRoute("/$")({
  loader: async ({ params, parentMatchPromise }) => {
    const { loaderData: site } = await parentMatchPromise;
    const url = `/${params._splat?.replace(/\/$/, "") ?? ""}`;
    const page = site?.pages.find((page) => page.url === url);
    if (!page) throw notFound();
    await (texts.getPage(page.path)?.preload() ??
      Promise.all([loadContract(), loadReference()]));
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
  const Content = texts.getPage(page.path) ? Text : Reference;
  return (
    <Suspense>
      <Content {...page} />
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

function Reference({ path, title, description }: PageEntry) {
  const { ApiReference } = use(loadReference());
  const area = apiPages(use(loadContract())).find(({ name }) => name === title);
  if (!area) throw new Error(`no calls for ${path}`);
  return (
    <DocsPage toc={area.toc} footer={{ children: <SiteNote /> }}>
      <DocsTitle>{title}</DocsTitle>
      <DocsDescription>{description}</DocsDescription>
      <DocsBody>
        <ApiReference operations={area.operations} />
      </DocsBody>
    </DocsPage>
  );
}
