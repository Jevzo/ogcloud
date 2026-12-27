import { createRouter } from "@tanstack/react-router";
import { routeTree } from "./generated/route-tree.ts";

export function getRouter() {
  return createRouter({
    routeTree,
    // Every page is a folder with a file, whose address ends with a slash.
    trailingSlash: "always",
    scrollRestoration: true,
  });
}
