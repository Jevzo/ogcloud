import { type TestContext, test } from "node:test";
import { npcCreate, npcDelete } from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import { join, leave, message, type Player } from "../bots.ts";
import { GROUPS } from "../seed.ts";
import { groupOf, moveTo, playerName, scenario } from "../suite.ts";
import { eventually } from "../wait.ts";

// Fabric and NeoForge backends behind the same proxies (D-0262): moves, rank teams and NPCs, all drawn with
// Minecraft's own packets (D-0267), and `/ogcloud` from the shared vanilla module.
const { context } = scenario();

// The seeded lobby holds four players a server: bots that stayed until the file ended filled it, and a move into a
// full lobby leaves its player in place (D-0176), so each scenario's bots leave when it ends.
function playersOf(t: TestContext): Player[] {
  const players: Player[] = [];
  t.after(() => leave(...players));
  return players;
}

type Entity = Player["bot"]["entity"];

// The hub names its fake players so; the mod names the overworld as Paper does (D-0270).
const NPC_PROFILE = /^ogcnpc/;
const OVERWORLD = "world";
const TITLE = "E2E NPC";

const LOADERS = [
  { name: "Fabric", group: GROUPS.fabric },
  { name: "NeoForge", group: GROUPS.neoforge },
] as const;

for (const loader of LOADERS) {
  test(`the API moves players to the ${loader.name} backend, whose tablist teams arrive as packets`, async (t) => {
    const players = playersOf(t);
    const first = await join(context.target, playerName("mod"));
    players.push(first);
    await moveTo(context.api, first.name, loader.group);
    // Only the modded server shows the second player to the first, so the team proves its packets.
    const second = await join(context.target, playerName("loom"));
    players.push(second);
    await moveTo(context.api, second.name, loader.group);
    await eventually(
      `${first.name} to see ${second.name} in a rank team`,
      () => first.bot.teamMap[second.name],
    );
    await moveTo(context.api, first.name, GROUPS.lobby);
    await moveTo(context.api, second.name, GROUPS.lobby);
  });

  test(`an NPC on the ${loader.name} backend shows to a player beside it, and a click moves them to the lobby`, async (t) => {
    const players = playersOf(t);
    const player = await join(context.target, playerName("click"));
    players.push(player);
    await moveTo(context.api, player.name, loader.group);
    const at = await eventually(
      `${player.name} to stand on the ${loader.name} server`,
      () => player.bot.entity?.position,
    );
    const npc = expectStatus(
      await npcCreate(
        {
          groupId: loader.group,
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
      `Creating an NPC on the ${loader.name} group`,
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
      expectStatus(
        await npcDelete(npc.id, context.api),
        204,
        "Deleting the NPC",
      );
    }
  });

  test(`/ogcloud npc reaches the ${loader.name} server's own command, which refuses a player without the right`, async (t) => {
    const players = playersOf(t);
    const player = await join(context.target, playerName("command"));
    players.push(player);
    await moveTo(context.api, player.name, loader.group);
    // The proxy passes `/ogcloud npc` on to the backend; vanilla would answer an unknown command otherwise.
    player.bot.chat("/ogcloud npc list");
    await message(player, /You may not do that/);
  });
}

function fakePlayer(player: Player): Entity | undefined {
  return Object.values(player.bot.entities).find(
    (entity) =>
      entity.type === "player" && NPC_PROFILE.test(entity.username ?? ""),
  );
}
