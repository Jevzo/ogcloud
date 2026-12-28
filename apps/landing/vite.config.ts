import { everyPage, thirdParty } from "@ogcloud/ui/third-party";
import tailwindcss from "@tailwindcss/vite";
import { tanstackStart } from "@tanstack/react-start/plugin/vite";
import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

// Every page becomes a file: the build starts at the first one and follows the links.
export default defineConfig({
  plugins: [
    tailwindcss(),
    tanstackStart({
      router: { generatedRouteTree: "generated/route-tree.ts" },
      prerender: everyPage,
      pages: [{ path: "/" }],
      // The frame without a page, which Cloudflare sends for every address that has no file.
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
