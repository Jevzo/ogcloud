import {
  type Call,
  type NpcSettings,
  npcCreate,
  npcDelete,
} from "@ogcloud/api-client";
import { expectStatus } from "./api.ts";
import type { Player } from "./bots.ts";
import { runBeside } from "./suite.ts";
import { eventually } from "./wait.ts";

type Entity = Player["bot"]["entity"];

/** The main world's name on every platform (D-0270). */
export const OVERWORLD = "world";

// The hub names its fake players so.
const NPC_PROFILE = /^ogcnpc/;
const HEAD_HEIGHT = 1.62;
const LOOK_TOLERANCE = 0.3;

/** The fake players [player]'s client shows. */
export function npcsSeen(player: Player): Entity[] {
  return Object.values(player.bot.entities).filter(
    (entity) =>
      entity.type === "player" && NPC_PROFILE.test(entity.username ?? ""),
  );
}

/** Whether a line above an NPC, such as its title, shows [text] to [player]. */
export function readsAboveNpc(player: Player, text: string): boolean {
  return Object.values(player.bot.entities).some((entity) =>
    JSON.stringify(entity.metadata).includes(text),
  );
}

/** Whether [npc] turned its head to [player]. */
export function looksAt(npc: Entity, player: Player): boolean {
  const to = player.bot.entity.position;
  const expected = Math.atan2(npc.position.x - to.x, npc.position.z - to.z);
  const off = Math.atan2(
    Math.sin(npc.yaw - expected),
    Math.cos(npc.yaw - expected),
  );
  return Math.abs(off) < LOOK_TOLERANCE;
}

/** Clicks [npc] as vanilla clients before 26.1 do, "at" a point and plainly; ViaBackwards passes 26.x servers the first. */
export async function rightClick(player: Player, npc: Entity): Promise<void> {
  await player.bot.activateEntityAt(npc, npc.position.offset(0, 1, 0));
  await player.bot.activateEntity(npc);
}

/** Runs [body] while the NPC [settings] describes stands on its group's servers. */
export async function withNpc<T>(
  api: Call,
  settings: NpcSettings,
  body: () => Promise<T>,
): Promise<T> {
  const npc = expectStatus(
    await npcCreate(settings, api),
    201,
    `Creating an NPC on the ${settings.groupId} group`,
  );
  try {
    return await body();
  } finally {
    expectStatus(await npcDelete(npc.id, api), 204, "Deleting the NPC");
  }
}

/** A lit strip of flat ground in the air with a kerb along both sides, from a player's feet eastwards. */
export interface Strip {
  readonly x: number;
  readonly y: number;
  readonly z: number;
}

// Above any terrain and below 1.8's height limit; lit, so that nothing hostile spawns on it.
const STRIP_HEIGHT = 250;
const STRIP_HALF_WIDTH = 4;
const STRIP_BLOCK = "glowstone";

/** Builds a strip of [length] blocks on [player]'s server and puts them on its western end. */
export async function standOnStrip(
  api: Call,
  player: Player,
  length: number,
): Promise<Strip> {
  const { bot, name } = player;
  const run = (command: string) => runBeside(api, name, command);
  const at = await eventually(`${name} to stand on a server`, () =>
    bot.entity?.position.floored(),
  );
  const [floor, feet, north, south] = [
    STRIP_HEIGHT,
    STRIP_HEIGHT + 1,
    at.z - STRIP_HALF_WIDTH,
    at.z + STRIP_HALF_WIDTH,
  ];
  const box = (fromY: number, fromZ: number, toY: number, toZ: number) =>
    `${at.x - 2} ${fromY} ${fromZ} ${at.x + length} ${toY} ${toZ}`;
  // An earlier strip's kerb may cross this one's way.
  const fills = [
    `${box(feet, north, feet + 1, south)} air`,
    `${box(floor, north, floor, south)} ${STRIP_BLOCK}`,
    `${box(feet, north, feet, north)} ${STRIP_BLOCK}`,
    `${box(feet, south, feet, south)} ${STRIP_BLOCK}`,
  ];
  const strip = { x: at.x + 0.5, y: feet, z: at.z + 0.5 };
  // Chunks the player has not loaded yet refuse blocks, so both are repeated until the player stands there.
  await eventually(`${name} to stand on the strip`, async () => {
    for (const fill of fills) {
      await run(`fill ${fill}`);
    }
    await run(`tp ${name} ${strip.x} ${strip.y} ${strip.z}`);
    const ground = (x: number) =>
      bot.blockAt(at.offset(x, STRIP_HEIGHT - at.y, 0))?.name;
    return ground(0) === STRIP_BLOCK && bot.entity.position.y === strip.y
      ? true
      : undefined;
  });
  return strip;
}

const ARRIVED = 0.4;
const FELL = 2;
const WALK_MS = 60_000;

/**
 * Walks [player] in a straight line to [x], [z] with the client's own physics; falling, being cut off or stopped by the
 * [signal] fails.
 */
export async function walkTo(
  player: Player,
  x: number,
  z: number,
  signal?: AbortSignal,
): Promise<void> {
  const { bot, name } = player;
  const height = bot.entity.position.y;
  bot.physicsEnabled = true;
  try {
    await new Promise<void>((resolve, reject) => {
      const stop = (error?: Error) => {
        clearTimeout(timer);
        bot.off("physicsTick", step);
        bot.off("end", cutOff);
        signal?.removeEventListener("abort", stopped);
        bot.clearControlStates();
        error === undefined ? resolve() : reject(error);
      };
      const where = () => `${name} at ${bot.entity.position}`;
      const timer = setTimeout(
        () => stop(new Error(`${where()} did not reach ${x}, ${z}`)),
        WALK_MS,
      );
      const cutOff = () => stop(new Error(`${name} was cut off on the way`));
      const stopped = () => stop(new Error(`${where()} was stopped`));
      const step = () => {
        const { position } = bot.entity;
        if (position.y < height - FELL) {
          stop(new Error(`${where()} fell off the way to ${x}, ${z}`));
        } else if (Math.hypot(position.x - x, position.z - z) < ARRIVED) {
          stop();
        } else {
          const ahead = position.offset(
            x - position.x,
            HEAD_HEIGHT,
            z - position.z,
          );
          void bot.lookAt(ahead, true);
          bot.setControlState("forward", true);
        }
      };
      bot.on("physicsTick", step);
      bot.once("end", cutOff);
      signal?.addEventListener("abort", stopped);
    });
  } finally {
    bot.physicsEnabled = false;
  }
}
