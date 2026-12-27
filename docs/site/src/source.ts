import { loader } from "fumadocs-core/source";
import { defineDocs } from "fumadocs-mdx/macro";

const pages = defineDocs({ dir: "content" });

/** The pages' texts, which the browser fetches one by one. */
export const texts = pages.client();

/** Every page with its title and place in the sidebar. The bundler leaves it empty in the browser: read `site-index.ts` there. */
export const source = loader(pages.toFumadocsSource(), { baseUrl: "/" });
