import assert from "node:assert/strict";
import { type TestContext, test } from "node:test";
import {
  permissionGroupCreate,
  permissionGroupDelete,
  playerTransfer,
  rankSet,
} from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import {
  type BedrockPlayer,
  bedrockServerList,
  joinBedrock,
} from "../bedrock.ts";
import { join, leave, recordComponents } from "../bots.ts";
import { GROUPS } from "../seed.ts";
import {
  groupOf,
  moveTo,
  onlinePlayer,
  playerName,
  scenario,
  withNetworkSettings,
} from "../suite.ts";
import { targetFromEnv } from "../target.ts";
import { eventually } from "../wait.ts";

// Bedrock players join through the load balancer and Geyser (D-0286), and are ordinary players from the proxy on.
const { context } = scenario();
const skip =
  targetFromEnv().bedrock === undefined &&
  "OGCLOUD_E2E_BEDROCK names no Bedrock address";

async function bedrockPlayer(
  t: TestContext,
  scheme: "https" | "http",
): Promise<BedrockPlayer> {
  const player = await joinBedrock(
    `${scheme}://${context.target.bedrock}`,
    playerName("bed"),
  );
  t.after(() => player.leave());
  return player;
}

// Clients try HTTPS first and turn to plain HTTP when that fails.
for (const scheme of ["https", "http"] as const) {
  test(`a Bedrock player joins over ${scheme} and lands in the lobby`, {
    skip,
  }, async (t) => {
    const player = await bedrockPlayer(t, scheme);
    assert.equal(
      await eventually(`${player.name} to be on a backend`, () =>
        groupOf(context.api, player.name),
      ),
      GROUPS.lobby,
    );
  });
}

test("a Bedrock player's rank shows to them and to Java players", {
  skip,
}, async (t) => {
  const bedrock = await bedrockPlayer(t, "https");
  const java = await join(context.target, playerName("java"));
  t.after(() => leave(java));
  const rank = playerName("rank");
  expectStatus(
    await permissionGroupCreate(
      {
        id: rank,
        settings: {
          name: "Bedrock",
          weight: 5,
          defaultGroup: false,
          display: {
            chatPrefix: `<gold>[${rank}]</gold> `,
            chatSuffix: "<gray>:</gray> ",
            nameFormat: "<gold>{name}</gold>",
            tabPrefix: "",
          },
          permissions: {},
        },
      },
      context.api,
    ),
    201,
    "Creating a rank",
  );
  t.after(async () =>
    expectStatus(
      await permissionGroupDelete(rank, context.api),
      204,
      "Deleting the rank",
    ),
  );
  const online = await eventually(`${bedrock.name} to be online`, () =>
    onlinePlayer(context.api, bedrock.name),
  );
  expectStatus(
    await rankSet(
      online.uuid,
      { permissionGroupId: rank, duration: "-1" },
      context.api,
    ),
    200,
    "Giving the Bedrock player the rank",
  );

  // Another scenario may have left a second lobby running, and only players on one server read each other's chat.
  const serverOf = async (name: string) =>
    (await onlinePlayer(context.api, name))?.session.serverId ?? undefined;
  const server = await eventually(`${java.name} to be on a server`, () =>
    serverOf(java.name),
  );
  expectStatus(
    await playerTransfer(online.uuid, { serverId: server }, context.api),
    202,
    "Moving the Bedrock player to the Java player",
  );
  await eventually(`${bedrock.name} to be beside ${java.name}`, async () =>
    (await serverOf(bedrock.name)) === server ? server : undefined,
  );

  const seenByJava = recordComponents(java);
  const line = "hello from Bedrock";
  await eventually(`${java.name} to read the ranked line`, () => {
    // The rank reaches the server a moment after the API's answer.
    bedrock.say(line);
    return seenByJava.find(
      (json) => json.includes(line) && json.includes(rank),
    );
  });
  await eventually(`${bedrock.name} to read their own ranked line`, () =>
    bedrock.lines.find((text) => text.includes(line) && text.includes(rank)),
  );
  java.bot.chat("hello from Java");
  await eventually(`${bedrock.name} to read the Java player's line`, () =>
    bedrock.lines.find((text) => text.includes("hello from Java")),
  );
});

test("the API moves a Bedrock player to modded and 1.8.8 backends and kicks them", {
  skip,
}, async (t) => {
  const player = await bedrockPlayer(t, "https");
  for (const group of [GROUPS.fabric, GROUPS.legacy, GROUPS.lobby]) {
    await moveTo(context.api, player.name, group);
  }
  const online = await eventually(`${player.name} to be online`, () =>
    onlinePlayer(context.api, player.name),
  );
  const reason = `E2E kick ${playerName("")}`;
  expectStatus(
    await playerTransfer(
      online.uuid,
      { kickMessage: `<red>${reason}</red>` },
      context.api,
    ),
    202,
    "Kicking the Bedrock player",
  );
  assert.match(
    await eventually(`${player.name} to be kicked`, player.kicked),
    new RegExp(reason),
  );
});

test("the Bedrock server list shows the network's own texts", {
  skip,
}, async () => {
  const motd = playerName("motd");
  await withNetworkSettings(context.api, { motd }, "Changing the MOTD", () =>
    eventually("the Bedrock server list to show the MOTD", async () => {
      const shown = await bedrockServerList(
        `https://${context.target.bedrock}`,
      );
      return JSON.stringify(shown).includes(motd) || undefined;
    }),
  );
});
