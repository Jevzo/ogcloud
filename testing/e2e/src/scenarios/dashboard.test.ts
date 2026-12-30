import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { after, test } from "node:test";
import {
  groupDelete,
  groupGet,
  serverList,
  templateList,
} from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import { inChromium, openDashboard } from "../chromium.ts";
import { scenario } from "../suite.ts";
import { zip } from "../zip.ts";

// A small server pack on Modrinth with a release for the profiles' Minecraft version; it moves with them.
const PACK = "Server Optimization";
const PROFILE = "Fabric 26.3";
const IMPORT_TIMEOUT_MS = 180_000;
const { context } = scenario();
// Its own name for every run, since a deleted group keeps its name while it can be restored (D-0043).
const group = `pack-${randomBytes(3).toString("hex")}`;

after(async () => {
  await groupDelete(group, context.api);
});

test("a group is created from a modpack in the dashboard, and an unfit pack is refused there", async () => {
  await inChromium(async (page) => {
    await openDashboard(
      page,
      context.target,
      context.state.owner,
      "/groups/new",
    );
    await page.getByLabel("Name", { exact: true }).fill(group);
    await page.getByLabel("Runtime", { exact: true }).click();
    await page.getByRole("option", { name: PROFILE }).click();

    // Modrinth is read from this browser (D-0268), so its CSP is part of what this proves.
    await page.getByRole("button", { name: "Choose modpack" }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("Search Modrinth").fill(PACK);
    await dialog.getByRole("button", { name: PACK }).first().click();
    await dialog.getByRole("button", { name: "Use this pack" }).click();
    await page.getByRole("button", { name: "Create group" }).click();

    await page.waitForURL(`**/groups/${group}?section=templates`);
    const imported = page
      .getByRole("note")
      .filter({ hasText: "Modpack import is done" });
    await imported.waitFor({ timeout: IMPORT_TIMEOUT_MS });
    await imported.getByRole("button", { name: "Make active" }).click();
    await dialog.getByRole("button", { name: "Make active" }).click();
    // Exact, since the toast is announced to screen readers in a line of its own too.
    await page.getByText("Active version changed", { exact: true }).waitFor();

    await page.getByRole("button", { name: "Import modpack" }).click();
    await dialog.getByRole("radio", { name: "File" }).click();
    await dialog.locator("input[type=file]").setInputFiles({
      name: "old.mrpack",
      // What Windows calls a zip; the dashboard names the type itself.
      mimeType: "application/x-zip-compressed",
      buffer: Buffer.from(oldPack()),
    });
    await dialog.getByRole("button", { name: "Import", exact: true }).click();
    await page
      .getByRole("note")
      .filter({ hasText: "Modpack import failed" })
      .getByText("The pack is for Minecraft 1.20.1")
      .waitFor();
  });

  const versions = expectStatus(
    await templateList(group, context.api),
    200,
    "Listing the templates",
  );
  assert.deepEqual(
    versions.map(({ source, active }) => ({ source, active })),
    [{ source: "IMPORT", active: true }],
  );
  const { settings } = expectStatus(
    await groupGet(group, context.api),
    200,
    "Reading the group",
  );
  assert.equal(settings.maintenance, true);
  assert.deepEqual(
    expectStatus(
      await serverList({ groupId: group }, context.api),
      200,
      "Listing the servers",
    ),
    [],
  );
});

function oldPack(): Uint8Array {
  return zip({
    "modrinth.index.json": JSON.stringify({
      formatVersion: 1,
      game: "minecraft",
      versionId: "1.0.0",
      name: "OgCloud E2E, too old",
      files: [],
      dependencies: { minecraft: "1.20.1", "fabric-loader": "0.20.1" },
    }),
    "overrides/config/ogcloud-e2e.txt": "never read",
  });
}
