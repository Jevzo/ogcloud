import { fileURLToPath } from "node:url";
import { defineConfig, devices } from "@playwright/test";
import { DEV_PORT, MOCKS_MODE } from "./vite.config.ts";
import { LOGIN_DEV_PORT } from "./vite.login.config.ts";

export default defineConfig({
  testDir: "screenshots",
  outputDir: fileURLToPath(
    new URL("../../build/screenshots/web/results", import.meta.url),
  ),
  reporter: "list",
  use: {
    ...devices["Desktop Chrome"],
    baseURL: `http://localhost:${DEV_PORT}`,
    // Clock labels in screenshots match the fixtures' UTC times on every machine.
    timezoneId: "UTC",
  },
  // Never reused: any server on these ports would pass the check, a dashboard dev server without fixtures included, and
  // the shots would show it or time out.
  webServer: [
    {
      command: `pnpm exec vite --mode ${MOCKS_MODE}`,
      cwd: import.meta.dirname,
      url: `http://localhost:${DEV_PORT}`,
      reuseExistingServer: false,
    },
    {
      command: `pnpm exec vite --config vite.login.config.ts --mode ${MOCKS_MODE}`,
      cwd: import.meta.dirname,
      url: `http://localhost:${LOGIN_DEV_PORT}/login/`,
      reuseExistingServer: false,
    },
  ],
});
