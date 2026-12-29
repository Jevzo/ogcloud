import { createFileRoute } from "@tanstack/react-router";
import { Dashboard } from "../parts/dashboard.tsx";
import { End } from "../parts/end.tsx";
import { Evening } from "../parts/evening.tsx";
import { Hero } from "../parts/hero.tsx";
import { Moderation } from "../parts/moderation.tsx";
import { Plugins } from "../parts/plugins.tsx";
import { Runs } from "../parts/runs.tsx";
import { Standing } from "../parts/standing.tsx";
import { Terms } from "../parts/terms.tsx";
import { siteUrl } from "../site.ts";

export const Route = createFileRoute("/")({
  head: () => ({ links: [{ rel: "canonical", href: `${siteUrl}/` }] }),
  component: Landing,
});

function Landing() {
  return (
    <>
      <Hero />
      <Evening />
      <Dashboard />
      <Moderation />
      <Runs />
      <Plugins />
      <Terms />
      <Standing />
      <End />
    </>
  );
}
