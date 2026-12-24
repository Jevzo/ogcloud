import { test } from "node:test";
import { join, message } from "../bots.ts";
import {
  npcsSeen,
  OVERWORLD,
  readsAboveNpc,
  rightClick,
  withNpc,
} from "../npcs.ts";
import { GROUPS } from "../seed.ts";
import { groupOf, moveTo, playerName, playersOf, scenario } from "../suite.ts";
import { eventually } from "../wait.ts";

// Fabric and NeoForge backends behind the same proxies (D-0262): moves, rank teams and NPCs, all drawn with
// Minecraft's own packets (D-0267), and `/ogcloud` from the shared vanilla module.
const { context } = scenario();

const TITLE = "E2E NPC";

const LOADERS = [
  { name: "Fabric", group: GROUPS.fabric },
  { name: "NeoForge", group: GROUPS.neoforge },
] as const;

for (const loader of LOADERS) {
  test(`the API moves players to the ${loader.name} backend, which shows them in rank teams and rank chat`, async (t) => {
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
    second.bot.chat("hello mods");
    // Vanilla's own line would read "<name> hello mods".
    await message(first, new RegExp(`(?<!<)${second.name}[^>]*hello mods`));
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
    const npc = {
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
    };
    await withNpc(context.api, npc, async () => {
      const seen = await eventually(
        `${player.name} to see the NPC and its title`,
        () => (readsAboveNpc(player, TITLE) ? npcsSeen(player)[0] : undefined),
      );
      await eventually(
        `a click to move ${player.name} to the lobby`,
        async () => {
          await rightClick(player, seen);
          return (await groupOf(context.api, player.name)) === GROUPS.lobby
            ? true
            : undefined;
        },
      );
    });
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
