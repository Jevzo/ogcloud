import { defineDocs } from "fumadocs-mdx/macro";

export const pages = defineDocs({ dir: "content" });

/** The pages' texts, which the browser fetches one by one. */
export const texts = pages.client();
