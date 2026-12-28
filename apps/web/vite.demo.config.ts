import { thirdParty } from "@ogcloud/ui/third-party";
import tailwindcss from "@tailwindcss/vite";
import react from "@vitejs/plugin-react";
import { defineConfig, type Plugin } from "vite";
import { WEBSITE } from "./src/demo/links.ts";

const DESCRIPTION =
  "OgCloud's dashboard with made-up players, to click through. It runs in your browser alone.";
// The dashboard has no layout for phones (D-0170), so they show the smallest one, zoomed out.
const SMALLEST_LAYOUT = 1280;

/** The dashboard's page as the demo needs it: static hosting fills in no nonce, and links to it show what it is. */
const demoPage: Plugin = {
  name: "ogcloud-demo-page",
  transformIndexHtml: (html) => ({
    html: html
      .replace(/\s*<!--.*?-->\s*<meta name="csp-nonce"[^>]*>/s, "")
      .replace(
        "width=device-width, initial-scale=1",
        `width=${SMALLEST_LAYOUT}`,
      )
      .replace("<title>OgCloud</title>", "<title>OgCloud: demo</title>"),
    tags: [
      { tag: "meta", attrs: { name: "description", content: DESCRIPTION } },
      {
        tag: "meta",
        attrs: { property: "og:title", content: "OgCloud: demo" },
      },
      {
        tag: "meta",
        attrs: { property: "og:description", content: DESCRIPTION },
      },
      {
        tag: "meta",
        attrs: { property: "og:image", content: `${WEBSITE}/preview.png` },
      },
    ],
  }),
};

/** The public demo at demo.ogcloud.dev (D-0357): the dashboard on made-up data, built into files of its own. */
export default defineConfig({
  plugins: [react(), tailwindcss(), demoPage, thirdParty()],
  publicDir: false,
  cacheDir: `${import.meta.dirname}/node_modules/.vite-demo`,
  build: { outDir: "dist-demo", emptyOutDir: true },
});
