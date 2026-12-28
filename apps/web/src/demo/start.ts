import type { QueryClient } from "@tanstack/react-query";
import { setupWorker } from "msw/browser";
import { invalidatePaths } from "../queries.ts";
import { handlersOf } from "./handlers.ts";
import { DemoNetwork } from "./network.ts";

// In place of the event stream, which tells a real dashboard at once what changed.
const LOOK_AGAIN_MS = 3_000;
const MOVING = [
  "/api/v1/overview",
  "/api/v1/servers",
  "/api/v1/groups",
  "/api/v1/jobs",
  "/api/v1/logs/scaling",
  "/api/v1/players",
];

/**
 * Answers every call inside this page, so none leaves the browser; the site's CSP refuses any that tried. msw only does
 * so where there are no service workers, so the demo hides them, and visitors get none installed.
 */
export async function startDemo(queries: QueryClient): Promise<void> {
  Reflect.deleteProperty(Navigator.prototype, "serviceWorker");
  const network = new DemoNetwork(Date.now);
  await setupWorker(...handlersOf(network)).start({ quiet: true });
  setInterval(() => void invalidatePaths(queries, MOVING), LOOK_AGAIN_MS);
}
