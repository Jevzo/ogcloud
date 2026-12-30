import { layout, motion, themeNames } from "@ogcloud/tokens";
import { type Page, test } from "@playwright/test";
import { cases } from "../src/mocks/cases.ts";
import {
  MOCK_NOW,
  onlinePlayers,
  servers,
  users,
} from "../src/mocks/fixtures.ts";
import { chatRules, punishmentTemplates } from "../src/mocks/moderation.ts";

// The dashboard against orval's mocks (D-0211), at the smallest layout and a large monitor (D-0170, D-0231).
const OUT = new URL("../../../build/screenshots/web/", import.meta.url)
  .pathname;
const VIEWPORTS = layout.reviewViewports;
const THEMES = themeNames;
// Counters count up and charts draw in once their data is there.
const SETTLED_MS = motion.countUpMs + motion.durationMs.slow;
// A busy bedwars server for the server page.
const SERVER = servers.find((server) => server.gameState === "INGAME")?.id;
const PAGES = [
  "/",
  "/servers",
  `/servers/${SERVER}`,
  "/groups",
  "/groups/new",
  "/groups/bedwars",
  // Its last save failed.
  "/groups/smp",
  "/players",
  `/players/${onlinePlayers[1]?.uuid}`,
  "/permissions",
  "/permissions/owner",
  "/network",
  "/npcs",
  "/npcs/0195b1d2-7c4e-7a10-9f3e-0000000a0001",
  "/portals",
  "/portals/0195b1d2-7c4e-7a10-9f3e-0000000d0001",
  "/cases",
  `/cases/${cases[1]?.case.id}`,
  "/punishments",
  "/moderation",
  "/moderation/templates/new",
  `/moderation/templates/${punishmentTemplates[1]?.id}`,
  "/moderation?section=rules",
  "/moderation/rules/new",
  `/moderation/rules/${chatRules[3]?.id}`,
  "/users",
  `/users/${users[2]?.id}`,
  "/roles",
  "/roles/builder",
  "/clients",
  "/clients/oc_2f6b9d1c8e4a",
  // A platform in trouble.
  "/activity?section=alerts&problems",
  "/privacy",
  "/account",
] as const;

/** Once in a test: with the clock set, a second page stays at the start of its entrance, so nothing of it shows. */
async function open(
  page: Page,
  path: string,
  theme: string,
  landmark: "navigation" | "main" = "navigation",
) {
  await page.addInitScript(
    (chosen) =>
      localStorage.setItem(
        "ogcloud.preferences",
        JSON.stringify({ theme: chosen }),
      ),
    theme,
  );
  await page.clock.setFixedTime(MOCK_NOW);
  await page.goto(path);
  await page.getByRole(landmark).first().waitFor();
  await page.evaluate(() => document.fonts.ready);
  await page.waitForTimeout(SETTLED_MS);
}

const slug = (path: string) =>
  path === "/"
    ? "overview"
    : path.startsWith("/activity")
      ? "alerts"
      : path.startsWith("/servers/")
        ? "server"
        : path.startsWith("/players/")
          ? "player"
          : path.startsWith("/npcs/")
            ? "npc"
            : path.startsWith("/portals/")
              ? "portal"
              : path.startsWith("/cases/")
                ? "case"
                : path.startsWith("/moderation/templates/0")
                  ? "punishment-template"
                  : path.startsWith("/moderation?section=rules")
                    ? "chat-rules"
                    : path.startsWith("/moderation/rules/0")
                      ? "chat-rule"
                      : path.startsWith("/users/")
                        ? "user"
                        : path.startsWith("/roles/")
                          ? "role"
                          : path.startsWith("/clients/")
                            ? "client"
                            : path.slice(1).replaceAll("/", "-");

for (const theme of THEMES) {
  for (const viewport of VIEWPORTS) {
    for (const path of PAGES) {
      test(`${slug(path)}, ${theme}, ${viewport.name}`, async ({ page }) => {
        await page.setViewportSize(viewport);
        await open(page, path, theme);
        await page.screenshot({
          path: `${OUT}${slug(path)}-${theme}-${viewport.name}.png`,
        });
      });
    }
  }

  for (const [name, path] of [
    ["unknown", "/nonsense"],
    ["not-allowed", "/users?as=helper"],
    ["no-access", "/?as=nobody"],
    ["link-required", "/?as=unlinked"],
  ] as const) {
    test(`${name}, ${theme}`, async ({ page }) => {
      await page.setViewportSize(VIEWPORTS[0]);
      await open(page, path, theme, "main");
      await page.screenshot({ path: `${OUT}${name}-${theme}.png` });
    });
  }

  test(`shell overlays, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/", theme);
    await page.keyboard.press("ControlOrMeta+k");
    await page.getByRole("dialog").waitFor();
    await page.keyboard.type("lob");
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}palette-${theme}.png` });
    await page.keyboard.press("Escape");
    await page.getByRole("button", { name: /mira/ }).click();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}account-menu-${theme}.png` });
  });

  test(`unsaved edits, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/groups/bedwars", theme);
    await page.getByLabel("Fewest servers").fill("3");
    await page.getByLabel("Most servers").fill("24");
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}save-bar-${theme}.png` });
  });

  test(`a toast, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/groups/bedwars", theme);
    await page.getByLabel("Fewest servers").fill("3");
    await page.getByRole("button", { name: "Save changes" }).click();
    await page.getByRole("status").filter({ hasText: "Saved" }).waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}toast-${theme}.png` });
  });

  test(`player dialogs, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, `/players/${onlinePlayers[1]?.uuid}`, theme);
    await page.getByRole("button", { name: "Set rank" }).click();
    await page.getByRole("dialog").waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}rank-dialog-${theme}.png` });
    await page.keyboard.press("Escape");
    await page.getByRole("button", { name: "Punish" }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByRole("combobox", { name: "Reason" }).click();
    await page.getByRole("option").first().waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}punish-templates-${theme}.png` });
    await page.getByRole("option", { name: /Spam/ }).click();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}punish-dialog-${theme}.png` });
    await dialog.getByRole("radio", { name: "Own reason" }).click();
    await dialog.getByRole("radio", { name: "Ban" }).click();
    await dialog.getByLabel("Reason").fill("Sold accounts in private messages");
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}punish-own-${theme}.png` });
  });

  test(`punishments, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/punishments", theme);
    await page.getByRole("cell", { name: "Insults" }).last().click();
    const drawer = page.getByRole("dialog");
    await drawer.waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}punishment-drawer-${theme}.png` });
    await drawer.getByRole("button", { name: "Shorten" }).click();
    await page.getByRole("dialog", { name: /Shorten/ }).waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}punishment-shorten-${theme}.png` });
  });

  test(`work on cases, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/cases", theme);
    await page.getByRole("cell", { name: "Griefing" }).click();
    await page.getByRole("dialog").waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}case-drawer-${theme}.png` });
    await page.getByRole("button", { name: "Open page" }).click();
    await page.getByRole("button", { name: "More actions" }).click();
    await page.getByRole("menuitem", { name: "Hand on" }).click();
    await page.getByRole("dialog").waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}case-assign-${theme}.png` });
  });

  test(`files of a case, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, `/cases/${cases[1]?.case.id}`, theme);
    const picture = page.getByRole("button", { name: /14\.03\.10/ });
    await picture.scrollIntoViewIfNeeded();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}case-files-${theme}.png` });
    await picture.click();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}case-file-${theme}.png` });
    await page.keyboard.press("ArrowLeft");
    await page.getByRole("button", { name: /in full size/ }).click();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}case-file-full-${theme}.png` });
  });

  test(`closing a case, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, `/cases/${cases[1]?.case.id}`, theme);
    await page.getByRole("button", { name: "Close case" }).click();
    await page.getByRole("dialog").waitFor();
    await page.getByRole("radio", { name: "Punished" }).click();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}case-close-${theme}.png` });
  });

  test(`chat rules, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/moderation?section=rules", theme);
    await page
      .getByRole("cell", { name: "Every" })
      .or(page.getByRole("cell", { name: "All but" }))
      .first()
      .click();
    await page.getByRole("dialog").waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}chat-rule-drawer-${theme}.png` });
    await page.getByRole("button", { name: "Open page" }).click();
    await page
      .getByRole("textbox", { name: "Message" })
      .fill("Look at shop.example.org");
    await page.getByRole("note").waitFor();
    await page.waitForTimeout(800);
    await page.screenshot({ path: `${OUT}chat-rule-try-${theme}.png` });
    await page.getByRole("radio", { name: "Capitals" }).click();
    await page.waitForTimeout(800);
    await page.screenshot({ path: `${OUT}chat-rule-capitals-${theme}.png` });
  });

  test(`a case of the chat filter, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, `/cases/${cases[2]?.case.id}`, theme);
    await page.screenshot({ path: `${OUT}case-filtered-${theme}.png` });
  });

  test(`a case of a plugin, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, `/cases/${cases[3]?.case.id}`, theme);
    await page.screenshot({ path: `${OUT}case-plugin-${theme}.png` });
  });

  test(`moderation texts, ${theme}`, async ({ page }) => {
    await open(page, "/moderation?section=texts", theme);
    for (const viewport of VIEWPORTS) {
      await page.setViewportSize(viewport);
      await page.waitForTimeout(800);
      await page.screenshot({
        path: `${OUT}moderation-texts-${theme}-${viewport.name}.png`,
      });
    }
  });

  test(`templates, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/groups/smp", theme);
    await page.getByRole("tab", { name: "Templates" }).click();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}templates-${theme}.png` });
  });

  test(`restarts, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/network", theme);
    await page.getByRole("button", { name: "More actions" }).first().click();
    await page.getByRole("menuitem", { name: "Restart network" }).click();
    await page.getByRole("dialog").waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}network-restart-${theme}.png` });
  });

  // For the README and the website.
  test(`a network without trouble, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/?calm", theme);
    await page.screenshot({ path: `${OUT}overview-calm-${theme}.png` });
  });

  test(`a missing EULA, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/?eulaPending&problems", theme);
    await page.screenshot({ path: `${OUT}overview-trouble-${theme}.png` });
    await page.getByRole("button", { name: "Request server" }).first().click();
    await page.getByRole("dialog").waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}request-server-${theme}.png` });
  });

  test(`modpack import, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/groups/modded?section=templates", theme);
    const start = page.getByRole("button", { name: "Import modpack" });
    await start.click();
    const dialog = page.getByRole("dialog");
    await dialog.getByRole("button", { name: /Vanilla Polished/ }).waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}import-search-${theme}.png` });
    await dialog.getByRole("button", { name: /Vanilla Polished/ }).click();
    await dialog
      .getByRole("combobox", { name: "Release" })
      .getByText("4.1.0+26.3")
      .waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}import-release-${theme}.png` });
    await dialog.getByRole("button", { name: "Import", exact: true }).click();
    await page
      .getByRole("note")
      .filter({ hasText: "Modpack import is done" })
      .waitFor();
    for (const viewport of VIEWPORTS) {
      await page.setViewportSize(viewport);
      await page.waitForTimeout(400);
      await page.screenshot({
        path: `${OUT}import-status-${theme}-${viewport.name}.png`,
      });
    }
    await start.click();
    await dialog.getByRole("radio", { name: "File" }).click();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}import-file-${theme}.png` });
  });

  test(`new group from a modpack, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/groups/new", theme);
    await page.getByLabel("Runtime", { exact: true }).click();
    await page.getByRole("option", { name: /^Fabric/ }).click();
    await page.getByRole("button", { name: "Choose modpack" }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByRole("button", { name: /Hearthside/ }).click();
    await dialog.getByRole("button", { name: "Use this pack" }).click();
    for (const viewport of VIEWPORTS) {
      await page.setViewportSize(viewport);
      await page.waitForTimeout(400);
      await page.screenshot({
        path: `${OUT}groups-new-pack-${theme}-${viewport.name}.png`,
      });
    }
  });

  test(`administration flows, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/account?section=security", theme);
    await page.screenshot({ path: `${OUT}account-security-${theme}.png` });
    await page.getByRole("button", { name: "Remove" }).first().click();
    await page.getByRole("dialog").waitFor();
    await page.waitForTimeout(300);
    await page.screenshot({ path: `${OUT}account-remove-totp-${theme}.png` });
  });

  test(`who has a rank, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/players?view=everyone&rank=vip", theme);
    await page.screenshot({ path: `${OUT}players-by-rank-${theme}.png` });
    await page.getByText("ends in").first().click();
    await page.getByRole("dialog").waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}player-drawer-${theme}.png` });
  });

  test(`what a rank allows, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/permissions/vip", theme);
    await page.getByRole("combobox", { name: "Permission node" }).click();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}rank-permissions-${theme}.png` });
  });

  test(`privacy search, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/privacy", theme);
    await page.getByRole("searchbox", { name: "Player name" }).fill("ki");
    await page.waitForTimeout(700);
    await page.screenshot({ path: `${OUT}privacy-search-${theme}.png` });
    await page.getByRole("radio", { name: "Dashboard users" }).click();
    await page.getByRole("searchbox", { name: "Username or email" }).fill("j");
    await page.waitForTimeout(700);
    await page.screenshot({ path: `${OUT}privacy-users-${theme}.png` });
  });

  test(`a new client, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/clients", theme);
    await page.getByRole("button", { name: "Create client" }).click();
    await page.getByRole("dialog").waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}clients-create-${theme}.png` });
  });

  test(`a new user, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/users", theme);
    await page.getByRole("button", { name: "Create user" }).click();
    await page.getByRole("button", { name: "Generate" }).click();
    await page.waitForTimeout(300);
    await page.screenshot({ path: `${OUT}users-create-${theme}.png` });
  });

  test(`setup wizard, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await page.addInitScript(
      (chosen) =>
        localStorage.setItem(
          "ogcloud.preferences",
          JSON.stringify({ theme: chosen }),
        ),
      theme,
    );
    await page.goto("/setup");
    await page.getByLabel("Setup token", { exact: true }).waitFor();
    await page.evaluate(() => document.fonts.ready);
    await page.screenshot({ path: `${OUT}setup-token-${theme}.png` });
    await page
      .getByLabel("Setup token", { exact: true })
      .fill("Hk3x9QmZ0tLw7pVb2nRc5sYd8fJg1aE4");
    await page.getByRole("button", { name: "Continue" }).click();
    await page.getByLabel("Username").fill("mira");
    await page.getByLabel("Email").fill("mira@ogwars.example");
    await page.screenshot({ path: `${OUT}setup-owner-${theme}.png` });
    await page.goto("/welcome?eulaPending");
    await page.getByRole("checkbox").waitFor();
    await page.waitForTimeout(300);
    await page.screenshot({ path: `${OUT}setup-eula-${theme}.png` });
    await page.goto("/welcome");
    await page.getByRole("button", { name: "Continue" }).click();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}setup-groups-${theme}.png` });
  });

  test(`activity, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/activity", theme);
    await page.screenshot({ path: `${OUT}activity-${theme}.png` });
    await page.getByRole("cell", { name: "Group changed" }).click();
    await page.getByRole("dialog").waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}activity-change-${theme}.png` });
    await page.keyboard.press("Escape");
    await page.getByRole("tab", { name: "Scaling" }).click();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}activity-scaling-${theme}.png` });
    await page.getByRole("tab", { name: "Jobs" }).click();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}jobs-${theme}.png` });
    await page.getByRole("cell", { name: /Runtime rollout/ }).click();
    await page.getByRole("dialog").waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}job-drawer-${theme}.png` });
  });

  test(`everyone on a server, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, `/servers/${SERVER}`, theme);
    await page.getByRole("button", { name: "Move players" }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByRole("radio", { name: "Server" }).click();
    await dialog.getByRole("combobox").click();
    await page.getByRole("option").first().click();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}move-players-${theme}.png` });
    await page.keyboard.press("Escape");
    await page.getByRole("button", { name: "More actions" }).first().click();
    await page.getByRole("menuitem", { name: "Kick players" }).click();
    await page.getByLabel("Message").fill("<red>Back in 5 minutes");
    await page.waitForTimeout(800);
    await page.screenshot({ path: `${OUT}kick-players-${theme}.png` });
  });

  test(`a rollout, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/network", theme);
    await page.getByRole("button", { name: "Roll out" }).first().click();
    await page.getByLabel("Servers at a time").fill("2");
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}rollout-dialog-${theme}.png` });
  });

  test(`what a form still needs, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/servers", theme);
    await page.getByRole("button", { name: "Run command" }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByRole("button", { name: "Run command" }).click();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}command-missing-${theme}.png` });
    await dialog.getByRole("radio", { name: "All servers" }).click();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}command-everywhere-${theme}.png` });
  });

  test(`a group without a name, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/groups/new", theme);
    await page.getByRole("button", { name: "Create group" }).click();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}groups-new-missing-${theme}.png` });
  });

  test(`maintenance of the default group, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, "/groups/lobby", theme);
    await page.getByRole("button", { name: "Start maintenance" }).click();
    await page.getByRole("dialog").waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}maintenance-default-${theme}.png` });
  });

  test(`stopping and killing a server, ${theme}`, async ({ page }) => {
    await page.setViewportSize(VIEWPORTS[0]);
    await open(page, `/servers/${SERVER}`, theme);
    await page.getByRole("button", { name: "Stop" }).click();
    await page.getByRole("dialog").waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}stop-dialog-${theme}.png` });
    await page.keyboard.press("Escape");
    // The header's menu comes first; the players listed below carry their own.
    await page.getByRole("button", { name: "More actions" }).first().click();
    await page.getByRole("menuitem", { name: "Kill" }).click();
    await page.getByRole("dialog").waitFor();
    await page.waitForTimeout(400);
    await page.screenshot({ path: `${OUT}kill-dialog-${theme}.png` });
  });
}
