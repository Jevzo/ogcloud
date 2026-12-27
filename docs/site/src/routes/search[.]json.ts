import { createFileRoute } from "@tanstack/react-router";
import { createFromSource } from "fumadocs-core/search/server";
import { source } from "../source.ts";

const search = createFromSource(source, { language: "english" });

/** The index the browser searches in, written once by the build. */
export const Route = createFileRoute("/search.json")({
  server: { handlers: { GET: () => search.staticGET() } },
});
