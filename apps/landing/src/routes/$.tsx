import { createFileRoute } from "@tanstack/react-router";
import { NotFound } from "../parts/not-found.tsx";
import { t } from "../texts.ts";

/** Every address without a page. */
export const Route = createFileRoute("/$")({
  head: () => ({ meta: [{ title: t("missing.pageTitle") }] }),
  component: NotFound,
});
