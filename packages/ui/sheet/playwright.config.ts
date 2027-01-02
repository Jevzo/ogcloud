import { fileURLToPath } from "node:url";
import { defineConfig, devices } from "@playwright/test";
import { SHEET_PORT } from "./vite.config.ts";

export default defineConfig({
  testDir: import.meta.dirname,
  testMatch: "screenshots.spec.ts",
  outputDir: fileURLToPath(
    new URL("../../../build/screenshots/ui/results", import.meta.url),
  ),
  reporter: "list",
  use: {
    ...devices["Desktop Chrome"],
    baseURL: `http://localhost:${SHEET_PORT}`,
  },
  webServer: {
    command: "pnpm exec vite",
    cwd: import.meta.dirname,
    url: `http://localhost:${SHEET_PORT}`,
    // Never reused: any server on the port would pass the check, and the shots would show it.
    reuseExistingServer: false,
  },
});
