import { createRouter } from "@tanstack/react-router";
import { NotFound } from "./components/not-found.tsx";
import { routeTree } from "./generated/route-tree.ts";

export function getRouter() {
  return createRouter({
    routeTree,
    // GitHub Pages serves a page as a folder and sends an address without the slash on to it.
    trailingSlash: "always",
    defaultPreload: "intent",
    scrollRestoration: true,
    defaultNotFoundComponent: NotFound,
  });
}
