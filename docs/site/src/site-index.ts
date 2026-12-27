import { createServerFn } from "@tanstack/react-start";
import { source } from "./source.ts";

/**
 * What every page needs to know of all the others. The build puts it into each page, and the root route keeps it from
 * then on, so the browser never asks for it: there is no server that could answer.
 */
export const loadSiteIndex = createServerFn().handler(async () => ({
  pageTree: await source.serializePageTree(source.getPageTree()),
  pages: source.getPages().map(({ path, url, data }) => ({
    path,
    url,
    title: data.title,
    description: data.description,
  })),
}));

export type PageEntry = Awaited<
  ReturnType<typeof loadSiteIndex>
>["pages"][number];
