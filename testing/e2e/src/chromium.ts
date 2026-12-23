import { chromium, type Page } from "@playwright/test";
import type { UserLogin } from "./login.ts";
import type { Target } from "./target.ts";
import { base32Decode, code, nextStepAt, step } from "./totp.ts";

// Generous for a cold cluster, where the dashboard's first answers and the sign-in redirects take a while.
const STEP_TIMEOUT_MS = 60_000;

/** Visits the cluster's pages in Chromium; fails on any CSP refusal (D-0219) or script error along the way. */
export async function inChromium<T>(
  visit: (page: Page) => Promise<T>,
): Promise<T> {
  const browser = await chromium.launch();
  try {
    // k3d and minikube serve a certificate from the internal CA, which this browser does not know.
    const context = await browser.newContext({ ignoreHTTPSErrors: true });
    context.setDefaultTimeout(STEP_TIMEOUT_MS);
    const page = await context.newPage();
    const refused: string[] = [];
    page.on("console", (message) => {
      if (message.text().includes("Content Security Policy"))
        refused.push(message.text());
    });
    const crashed: string[] = [];
    page.on("pageerror", (error) => crashed.push(error.message));

    const result = await visit(page);
    if (refused.length > 0)
      throw new Error(`The CSP refused: ${refused.join("; ")}`);
    if (crashed.length > 0)
      throw new Error(`The pages threw: ${crashed.join("; ")}`);
    return result;
  } finally {
    await browser.close();
  }
}

/** Fills in the login page's username and password, which the login pages (D-0212) then follow up on. */
export async function enterPassword(
  page: Page,
  user: UserLogin,
): Promise<void> {
  await page.getByLabel("Username or email").fill(user.username);
  await page.getByLabel("Password", { exact: true }).fill(user.password);
  await page.getByRole("button", { name: "Sign in", exact: true }).click();
}

/** Opens the dashboard at [path], signed in as [user] with an authenticator already enrolled. */
export async function openDashboard(
  page: Page,
  target: Target,
  user: UserLogin,
  path: string,
  now: () => Date = () => new Date(),
): Promise<void> {
  if (user.totpSecret === undefined)
    throw new Error(`${user.username} has no authenticator to sign in with`);
  const key = base32Decode(user.totpSecret);
  await page.goto(`${target.origin}${path}`);
  await enterPassword(page, user);
  const answer = async () => {
    await page.getByLabel("Code", { exact: true }).fill(code(key, step(now())));
    await page.getByRole("button", { name: "Continue" }).click();
    await page.waitForURL(
      (url) =>
        url.searchParams.has("error") || !url.pathname.startsWith("/login"),
    );
  };
  await answer();
  // The API refuses a code it has seen before (RFC 6238 §5.2), so a refused one is answered again in the next step.
  if (new URL(page.url()).pathname.startsWith("/login")) {
    await page.waitForTimeout(nextStepAt(now()).getTime() - now().getTime());
    await answer();
  }
  await page.getByRole("navigation").first().waitFor();
}
