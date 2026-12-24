import assert from "node:assert/strict";
import { test } from "node:test";
import { connect, join, LEGACY_VERSION, refusal } from "../bots.ts";
import { GROUPS } from "../seed.ts";
import { HEX_PROTOCOL, serverList } from "../status.ts";
import { moveTo, playerName, scenario, withNetworkSettings } from "../suite.ts";
import { eventually } from "../wait.ts";

// Transfers through the API, the 1.8.8 and Folia backends behind the same proxies, and network maintenance (v1 parity,
// D-0004).
const { context, players } = scenario();

// A 64 × 64 PNG in one colour, in base64.
const ICON =
  "iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAIAAAAlC+aJAAAAT0lEQVR42u3PQQkAAAgEsOtmASMa1Qi+hcEKLNXzWgQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQELguA9TEeJq3sWQAAAABJRU5ErkJggg==";

test("the API moves a player to the 1.8.8 backend and back to the lobby", async () => {
  const name = playerName("move");
  players.push(await join(context.target, name));

  await moveTo(context.api, name, GROUPS.legacy);
  await moveTo(context.api, name, GROUPS.lobby);
});

test("a 1.8 client plays on the 1.8.8 backend", async () => {
  const name = playerName("eight");
  players.push(await join(context.target, name, LEGACY_VERSION));

  await moveTo(context.api, name, GROUPS.legacy);
});

test("the API moves players to the Folia backend, whose tablist teams arrive as packets", async () => {
  const first = await join(context.target, playerName("folia"));
  players.push(first);
  await moveTo(context.api, first.name, GROUPS.folia);
  // Only the Folia server shows the second player to the first, so the team proves its packets (D-0135).
  const second = await join(context.target, playerName("region"));
  players.push(second);
  await moveTo(context.api, second.name, GROUPS.folia);
  await eventually(
    `${first.name} to see ${second.name} in a rank team`,
    () => first.bot.teamMap[second.name],
  );
  await moveTo(context.api, first.name, GROUPS.lobby);
});

test("network maintenance turns new players away until it ends", async () => {
  const marker = `E2E maintenance ${playerName("")}`;
  await withNetworkSettings(
    context.api,
    { maintenance: true, maintenanceKickMessage: marker },
    "Starting maintenance",
    async () => {
      const refused = connect(context.target, playerName("maint"));
      players.push(refused);
      assert.match(await refusal(refused), new RegExp(marker));
    },
  );
  // The load balancer and the proxies hear of the change a moment later.
  const name = playerName("after");
  players.push(
    await eventually("the network to let players in again", () =>
      join(context.target, name),
    ),
  );
});

test("the server list shows the icon saved with the settings and drops a removed one", async () => {
  for (const [serverIcon, shown] of [
    [ICON, `data:image/png;base64,${ICON}`],
    [null, undefined],
  ] as const) {
    await withNetworkSettings(
      context.api,
      { serverIcon },
      "Changing the server icon",
      () =>
        eventually(
          serverIcon === null
            ? "the server list to drop the icon"
            : "the server list to show the icon",
          async () => {
            const entry = await serverList(context.target, HEX_PROTOCOL);
            return entry.favicon === shown ? true : undefined;
          },
        ),
    );
  }
});
