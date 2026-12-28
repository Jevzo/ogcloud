import { everyPage, thirdParty } from "@ogcloud/ui/third-party";
import tailwindcss from "@tailwindcss/vite";
import { tanstackStart } from "@tanstack/react-start/plugin/vite";
import react from "@vitejs/plugin-react";
import { fumadocsMdx } from "fumadocs-mdx/vite";
import { defineConfig } from "vite";
import { apiContract } from "./src/api/plugin.ts";

// Every page becomes a file: the build starts at the first one and follows the links, the sidebar's included.
export default defineConfig({
  plugins: [
    apiContract(),
    fumadocsMdx(),
    tailwindcss(),
    tanstackStart({
      router: { generatedRouteTree: "generated/route-tree.ts" },
      prerender: everyPage,
      pages: [{ path: "/" }, { path: "/search.json" }],
      // The frame without a page, which GitHub Pages sends for every address that has no file.
      spa: {
        enabled: true,
        maskPath: "/404",
        prerender: { outputPath: "/404.html" },
      },
    }),
    react(),
    thirdParty(),
  ],
});
