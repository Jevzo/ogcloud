import { loader } from "fumadocs-core/source";
import { createOpenAPI } from "fumadocs-openapi/server";
import { type ApiPage, apiPages, loadContract } from "./api/contract.ts";
import { pages } from "./texts.ts";

const areas = apiPages(await loadContract());

const calls = await createOpenAPI({
  input: { api: loadContract },
  includeDocument: false,
}).staticSource({
  baseDir: "api",
  per: "custom",
  toPages: ({ id, create }) => {
    for (const { name, file, description, operations } of areas)
      create({
        type: "page",
        schemaId: id,
        path: `${file}.mdx`,
        info: { title: name, description },
        operations,
        webhooks: [],
      });
  },
});

/** So that the search finds a call by its address too. */
const addresses = ({ operations, toc }: ApiPage) =>
  operations.map(({ method, path }, call) => ({
    heading: toc[call]?.url.slice(1),
    content: `${method.toUpperCase()} ${path}`,
  }));
for (const page of calls.files) {
  const area = areas.find(({ file }) => page.path === `api/${file}.mdx`);
  if (area && page.type === "page")
    page.data.structuredData.contents.push(...addresses(area));
}

const sidebar = {
  type: "meta" as const,
  path: "api/meta.json",
  data: { pages: ["use-the-api", ...areas.map(({ file }) => file)] },
};

/** Every page with its title and place in the sidebar, for the build alone: in the browser read `site-index.ts`. */
export const source = loader(
  {
    texts: pages.toFumadocsSource(),
    api: { files: [...calls.files, sidebar] },
  },
  { baseUrl: "/" },
);
