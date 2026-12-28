import { loader } from "fumadocs-core/source";
import { createOpenAPI } from "fumadocs-openapi/server";
import { apiPages, loadContract } from "./api/contract.ts";
import { pages } from "./texts.ts";

const api = createOpenAPI({
  input: { api: loadContract },
  includeDocument: false,
});

/** Every page with its title and place in the sidebar, for the build alone: in the browser read `site-index.ts`. */
export const source = loader(
  {
    texts: pages.toFumadocsSource(),
    api: await api.staticSource({
      baseDir: "api",
      per: "custom",
      toPages: ({ id, document, create }) => {
        for (const { name, file, description, operations } of apiPages(
          document,
        ))
          create({
            type: "page",
            schemaId: id,
            path: `${file}.mdx`,
            info: { title: name, description },
            operations,
            webhooks: [],
          });
      },
    }),
  },
  { baseUrl: "/" },
);
