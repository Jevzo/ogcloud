import { setTimeout as sleep } from "node:timers/promises";
import {
  type Call,
  type PortalPlaceView,
  type PortalView,
  portalDelete,
  portalList,
} from "@ogcloud/api-client";
import { expectStatus } from "./api.ts";
import { message, type Player } from "./bots.ts";
import { OVERWORLD, type Strip } from "./npcs.ts";
import { runBeside } from "./suite.ts";
import { eventually } from "./wait.ts";

/** The two kinds as `/ogcloud portal wand` takes them. */
export type Kind = "nether" | "end";

interface Block {
  readonly x: number;
  readonly y: number;
  readonly z: number;
}

const ROUND = [".##.", "####", "####", ".##."];
const PAINTED = "#";
// Further than a hand reaches, so that every click is one in the air.
const AHEAD = 5;
// The column, or the row of one that lies flat, that somebody on the strip's middle walks into.
const ON_THE_WAY = 2;

/** The round portal that somebody paints who looks east from the start of [strip]: upright, or flat on the ground. */
export function roundPortal(kind: Kind, strip: Strip): PortalPlaceView {
  return {
    kind: kind === "end" ? "END" : "NETHER_Z",
    world: OVERWORLD,
    x: Math.floor(strip.x) + AHEAD,
    y: strip.y,
    z: Math.floor(strip.z) - ON_THE_WAY,
    rows: ROUND,
  };
}

// Wide enough that nobody on the strip's middle walks past it.
const ROW = ["#", "#", "#", "#", "#"];

/** Runs [body] while a row of Minecraft's own end portal lies across [strip], in [player]'s view. */
export async function withEndPortal(
  api: Call,
  player: Player,
  strip: Strip,
  body: (place: PortalPlaceView) => Promise<void>,
): Promise<void> {
  const [x, y, z] = [
    Math.floor(strip.x) + AHEAD,
    strip.y,
    Math.floor(strip.z) - ON_THE_WAY,
  ];
  const place = { kind: "END", world: OVERWORLD, x, y, z, rows: ROW } as const;
  const fill = (block: string) =>
    runBeside(
      api,
      player.name,
      `fill ${x} ${y} ${z} ${x} ${y} ${z + ROW.length - 1} ${block}`,
    );
  await fill("end_portal");
  try {
    await eventually(`${player.name} to see an end portal`, () =>
      showsPortal(player, place) ? true : undefined,
    );
    await body(place);
  } finally {
    await fill("air");
  }
}

function blocksOf({ kind, x, y, z, rows }: PortalPlaceView): Block[] {
  return rows.flatMap((row, line) =>
    [...row].flatMap((cell, column) => {
      if (cell !== PAINTED) {
        return [];
      }
      return kind === "END"
        ? [{ x: x + column, y, z: z + line }]
        : [{ x, y: y + rows.length - 1 - line, z: z + column }];
    }),
  );
}

// Clients before 1.13 call the nether's block "portal".
const PORTAL_BLOCK = /^(nether_portal|end_portal|portal)$/;

function showsAt({ bot }: Player, { x, y, z }: Block): boolean {
  const { position } = bot.entity;
  const at = position.offset(x - position.x, y - position.y, z - position.z);
  return PORTAL_BLOCK.test(bot.blockAt(at.floored())?.name ?? "");
}

/** Whether [player]'s client shows every block of the portal at [place]. */
export const showsPortal = (player: Player, place: PortalPlaceView): boolean =>
  blocksOf(place).every((block) => showsAt(player, block));

/** Whether it shows none of them. */
export const showsNoPortal = (
  player: Player,
  place: PortalPlaceView,
): boolean => !blocksOf(place).some((block) => showsAt(player, block));

// The new look goes out with the bot's next tick.
const TURN_MS = 100;
// Clicks less than 300 ms apart count as a held button, which draws a line.
const RELEASE_MS = 350;
const WAND = "blaze_rod";
const WAND_MS = 5_000;
const MIDDLE = 0.5;

/** Clicks with the wand where the crosshair meets the middle of [block], or the ground below it. */
async function click(
  { bot }: Player,
  { x, y, z }: Block,
  { button = "right", height = MIDDLE } = {},
): Promise<void> {
  const { position } = bot.entity;
  await bot.lookAt(
    position.offset(
      x + MIDDLE - position.x,
      y + height - position.y,
      z + MIDDLE - position.z,
    ),
    true,
  );
  await sleep(TURN_MS);
  if (button === "right") {
    bot.activateItem();
  } else {
    bot.swingArm("right");
  }
  await sleep(RELEASE_MS);
}

async function takeWand({ bot, name }: Player, kind: Kind): Promise<void> {
  bot.chat(`/ogcloud portal wand ${kind}`);
  await eventually(
    `${name} to hold the wand`,
    () => (bot.heldItem?.name === WAND ? true : undefined),
    WAND_MS,
  );
}

/** Takes the end portal at [place], which stands in the world, onto the wand with one click. */
export async function takeOver(
  player: Player,
  place: PortalPlaceView,
): Promise<void> {
  // The rank that allows it reaches the server a moment later; until then it refuses.
  await eventually(`${player.name} to start a portal`, async () => {
    await takeWand(player, "end");
    await message(player, /Paint with the blaze rod/, WAND_MS);
    return true;
  });
  await click(player, { ...place, z: place.z + ON_THE_WAY });
}

/** Paints the portal of [place] block by block, with one too many that a left click takes out again. */
export async function paint(
  player: Player,
  kind: Kind,
  place: PortalPlaceView,
): Promise<void> {
  const { name } = player;
  // The first click fixes the plane, so it has to meet the ground.
  const first = { x: place.x, y: place.y, z: place.z + ON_THE_WAY };
  // The rank that allows it reaches the server a moment later; until then it refuses.
  await eventually(`${name} to paint the first block of a portal`, async () => {
    await takeWand(player, kind);
    await click(player, first, { height: 0 });
    return showsAt(player, first) ? true : undefined;
  });
  const surplus = {
    x: place.x,
    y: kind === "end" ? place.y : place.y + place.rows.length - 1,
    z: place.z,
  };
  await eventually(`${name} to see what they paint`, async () => {
    const wanted = [...blocksOf(place), surplus];
    for (const block of wanted.filter((block) => !showsAt(player, block))) {
      await click(player, block);
    }
    return wanted.every((block) => showsAt(player, block)) ? true : undefined;
  });
  await eventually(`${name} to take a block out again`, async () => {
    await click(player, surplus, { button: "left" });
    return showsAt(player, surplus) ? undefined : true;
  });
}

// The painter keeps the drawing until the portal is there, for which the server looks once a second; no portal takes
// somebody who draws.
const DRAWING_ENDS_MS = 4_000;

/** Runs [body] while what [player] painted leads from the group they are on, [from], to the group [to]. */
export async function withPainted<T>(
  api: Call,
  player: Player,
  { name, from, to }: { name: string; from: string; to: string },
  body: (portal: PortalView) => Promise<T>,
): Promise<T> {
  player.bot.chat(`/ogcloud portal create ${name} ${to}`);
  const portal = await eventually(`the portal ${name} to be saved`, async () =>
    expectStatus(
      await portalList({ groupId: from }, api),
      200,
      `Listing the portals of ${from}`,
    ).find(({ settings }) => settings.name === name),
  );
  try {
    await sleep(DRAWING_ENDS_MS);
    return await body(portal);
  } finally {
    expectStatus(
      await portalDelete(portal.id, api),
      204,
      `Deleting the portal ${name}`,
    );
  }
}
