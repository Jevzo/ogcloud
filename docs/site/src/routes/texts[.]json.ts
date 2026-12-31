import { createFileRoute } from "@tanstack/react-router";
import { source } from "../source.ts";

/** Every page's text by section, which the support server's bot searches (D-0384). */
export const Route = createFileRoute("/texts.json")({
  server: {
    handlers: {
      GET: async () =>
        Response.json(
          await Promise.all(
            source.getPages().map(async ({ url, data }) => {
              const { title, description, structuredData } = data;
              return {
                url,
                title,
                description,
                ...(typeof structuredData === "function"
                  ? await structuredData()
                  : structuredData),
              };
            }),
          ),
        ),
    },
  },
});
