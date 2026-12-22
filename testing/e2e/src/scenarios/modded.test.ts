import { test } from "node:test";
import { npcCreate, npcDelete } from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import { join, message, type Player } from "../bots.ts";
import { GROUPS } from "../seed.ts";
import { groupOf, moveTo, playerName, scenario } from "../suite.ts";
import { eventually } from "../wait.ts";

// A Fabric backend behind the same proxies (D-0262): moves, rank teams and NPCs, all drawn with Minecraft's own
// packets (D-0267).
const { context, players } = scenario();

type Entity = Player["bot"]["entity"];

// The hub names its fake players so, and they live in the world the mod names by its dimension.
const NPC_PROFILE = /^ogcnpc/;
const OVERWORLD = "minecraft:overworld";
const TITLE = "E2E NPC";

test("the API moves players to the Fabric backend, whose tablist teams arrive as packets", async () => {
  const first = await join(context.target, playerName("fabric"));
  players.push(first);
  await moveTo(context.api, first.name, GROUPS.fabric);
  // Only the Fabric server shows the second player to the first, so the team proves its packets.
  const second = await join(context.target, playerName("loom"));
  players.push(second);
  await moveTo(context.api, second.name, GROUPS.fabric);
  await eventually(
    `${first.name} to see ${second.name} in a rank team`,
    () => first.bot.teamMap[second.name],
  );
  await moveTo(context.api, first.name, GROUPS.lobby);
  await moveTo(context.api, second.name, GROUPS.lobby);
});

test("an NPC on the Fabric backend shows to a player beside it, and a click moves them to the lobby", async () => {
  const player = await join(context.target, playerName("click"));
  players.push(player);
  await moveTo(context.api, player.name, GROUPS.fabric);
  const at = await eventually(
    `${player.name} to stand on the Fabric server`,
    () => player.bot.entity?.position,
  );
  const npc = expectStatus(
    await npcCreate(
      {
        groupId: GROUPS.fabric,
        location: {
          world: OVERWORLD,
          x: at.x + 2,
          y: at.y,
          z: at.z,
          yaw: 0,
          pitch: 0,
        },
        title: `<green>${TITLE}`,
        subtitle: "",
        lookAtPlayers: true,
        rightClick: { groupId: GROUPS.lobby },
      },
      context.api,
    ),
    201,
    "Creating an NPC on the Fabric group",
  );
  try {
    const body = await eventually(`${player.name} to see the NPC`, () =>
      fakePlayer(player),
    );
    await eventually(`${player.name} to see the NPC's title`, () =>
      Object.values(player.bot.entities).find((entity) =>
        JSON.stringify(entity.metadata).includes(TITLE),
      ),
    );
    await eventually(
      `a click to move ${player.name} to the lobby`,
      async () => {
        // A vanilla client clicks "at" a point first; ViaBackwards drops the plain interact for 26.x servers.
        player.bot.activateEntityAt(body, body.position.offset(0, 1, 0));
        return (await groupOf(context.api, player.name)) === GROUPS.lobby
          ? true
          : undefined;
      },
    );
  } finally {
    expectStatus(await npcDelete(npc.id, context.api), 204, "Deleting the NPC");
  }
});

test("/ogcloud npc reaches the Fabric server's own command, which refuses a player without the right", async () => {
  const player = await join(context.target, playerName("command"));
  players.push(player);
  await moveTo(context.api, player.name, GROUPS.fabric);
  // The proxy passes `/ogcloud npc` on to the backend; vanilla would answer an unknown command otherwise.
  player.bot.chat("/ogcloud npc list");
  await message(player, /You may not do that/);
});

function fakePlayer(player: Player): Entity | undefined {
  return Object.values(player.bot.entities).find(
    (entity) =>
      entity.type === "player" && NPC_PROFILE.test(entity.username ?? ""),
  );
}
