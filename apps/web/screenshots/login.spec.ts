import { fileURLToPath } from "node:url";
import { layout, themeNames } from "@ogcloud/tokens";
import { test } from "@playwright/test";
import { LOGIN_DEV_PORT } from "../vite.login.config.ts";

// The login pages' steps against fixtures (`?step=`, `?error`), in both themes; the name and the path after /login/.
const OUT = fileURLToPath(
  new URL("../../../build/screenshots/web/", import.meta.url),
);
const PAGES = [
  ["credentials", "?step=credentials"],
  ["credentials-error", "?step=credentials&error"],
  ["credentials-wait", "?step=credentials&error=wait"],
  ["credentials-limited", "?step=credentials&error=limited"],
  ["credentials-expired", "?step=credentials&error=expired"],
  ["totp", "?step=totp"],
  ["totp-error", "?step=totp&error"],
  ["passkey", "?step=passkey"],
  ["enrolment", "?step=enrolment"],
  ["add-passkey", "passkeys/new?step=done"],
] as const;

for (const theme of themeNames) {
  for (const [name, path] of PAGES) {
    test(`login ${name}, ${theme}`, async ({ page }) => {
      await page.addInitScript(
        (chosen) =>
          localStorage.setItem(
            "ogcloud.preferences",
            JSON.stringify({ theme: chosen }),
          ),
        theme,
      );
      await page.setViewportSize(layout.reviewViewports[0]);
      await page.goto(`http://localhost:${LOGIN_DEV_PORT}/login/${path}`);
      await page.getByRole("heading").first().waitFor();
      await page.evaluate(() => document.fonts.ready);
      await page.screenshot({
        path: `${OUT}login-${name}-${theme}.png`,
      });
      if (name === "enrolment") {
        await page.getByRole("button", { name: /Authenticator app/ }).click();
        await page.getByRole("img", { name: /Scan this code/ }).waitFor();
        await page.screenshot({
          path: `${OUT}login-enrolment-app-${theme}.png`,
        });
      }
    });
  }
}
