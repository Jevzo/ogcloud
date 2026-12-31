import { defineConfig } from "vite";

/** One file with everything in it, so the image needs Node alone. */
export default defineConfig({
  build: {
    ssr: "src/main.ts",
    target: "node26",
    // Asked for in case they are there: faster parts for the connection to Discord and to the database.
    rolldownOptions: {
      output: { entryFileNames: "[name].mjs" },
      external: ["zlib-sync", "bufferutil", "utf-8-validate", "pg-native"],
    },
  },
  ssr: { noExternal: true },
});
