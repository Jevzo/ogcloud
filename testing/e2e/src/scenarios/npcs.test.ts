import assert from "node:assert/strict";
import { test } from "node:test";
import { join, LEGACY_VERSION, STEADY_VERSION } from "../bots.ts";
import {
  looksAt,
  npcsSeen,
  OVERWORLD,
  readsAboveNpc,
  rightClick,
  standOnStrip,
  walkTo,
  withNpc,
} from "../npcs.ts";
import { GROUPS } from "../seed.ts";
import { groupOf, moveTo, playerName, playersOf, scenario } from "../suite.ts";
import { eventually } from "../wait.ts";

// NPCs through PacketEvents (D-0137) as a player meets them on foot; modded.test.ts has the mods' own packets.
const { context } = scenario();

// NPCs show within 48 blocks and turn to players within 8.
const NPC_AT = 60;
const BESIDE = 3;

const SERVERS = [
  {
    name: "Paper",
    group: GROUPS.lobby,
    to: GROUPS.legacy,
    version: STEADY_VERSION,
  },
  {
    name: "Folia",
    group: GROUPS.folia,
    to: GROUPS.lobby,
    version: STEADY_VERSION,
  },
  {
    name: "PandaSpigot",
    group: GROUPS.legacy,
    to: GROUPS.lobby,
    version: LEGACY_VERSION,
  },
] as const;

for (const { name, group, to, version } of SERVERS) {
  test(`a player walks up to an NPC on ${name}, which looks at them and sends them to another server`, async (t) => {
    const player = await join(context.target, playerName("walk"), version);
    playersOf(t).push(player);
    await moveTo(context.api, player.name, group);
    const start = await standOnStrip(context.api, player, NPC_AT);
    const location = {
      world: OVERWORLD,
      x: start.x + NPC_AT,
      y: start.y,
      z: start.z,
      yaw: 0,
      pitch: 0,
    };
    const title = `Walk ${name}`;
    const npc = {
      groupId: group,
      location,
      title: `<green>${title}`,
      subtitle: "",
      lookAtPlayers: true,
      rightClick: { groupId: to },
    };
    await withNpc(context.api, npc, async () => {
      // One made later beside the player: once it shows, the server has had the far one to show as well.
      const near = {
        ...npc,
        location: { ...location, x: start.x + BESIDE },
        title: `Near ${name}`,
      };
      await withNpc(context.api, near, async () => {
        await eventually(`${player.name} to see the NPC beside them`, () =>
          readsAboveNpc(player, near.title) ? true : undefined,
        );
        assert.ok(!readsAboveNpc(player, title), "an NPC shows from 60 blocks");
        assert.equal(npcsSeen(player).length, 1, "NPCs seen at the start");
      });
      await eventually("the NPC beside the player to go", () =>
        npcsSeen(player).length === 0 ? true : undefined,
      );
      await walkTo(player, location.x - BESIDE, start.z);
      const seen = await eventually(
        `${player.name} to see the NPC and its title`,
        () => (readsAboveNpc(player, title) ? npcsSeen(player)[0] : undefined),
      );
      await eventually(`the NPC to look at ${player.name}`, () =>
        looksAt(seen, player) ? true : undefined,
      );
      await eventually(`a click to move ${player.name} to ${to}`, async () => {
        await rightClick(player, seen);
        return (await groupOf(context.api, player.name)) === to
          ? true
          : undefined;
      });
    });
  });
}
