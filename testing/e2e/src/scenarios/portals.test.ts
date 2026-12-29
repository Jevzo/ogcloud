import assert from "node:assert/strict";
import { type TestContext, test } from "node:test";
import { groupCreate, groupDelete } from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import {
  join,
  LEGACY_VERSION,
  message,
  type Player,
  STEADY_VERSION,
} from "../bots.ts";
import { type Strip, standOnStrip, walkTo } from "../npcs.ts";
import {
  paint,
  roundPortal,
  showsNoPortal,
  showsPortal,
  takeOver,
  withEndPortal,
  withPainted,
} from "../portals.ts";
import { GROUPS, singleServer } from "../seed.ts";
import {
  arrival,
  giveRank,
  groupOf,
  moveTo,
  playerName,
  playersOf,
  runBeside,
  scenario,
} from "../suite.ts";
import { eventually } from "../wait.ts";

// Portals an admin paints with the wand, which move whoever walks into them (D-0361), and `/hub` (D-0362).
const { context } = scenario();

const STRIP_LENGTH = 14;
const ADMIN = { "ogcloud.admin.portal": "Painting portals" };

// None leads to the default group, where players land for many other reasons too.
const SERVERS = [
  { name: "Paper", from: GROUPS.lobby, to: GROUPS.legacy },
  { name: "Folia", from: GROUPS.folia, to: GROUPS.fabric },
  { name: "PandaSpigot", from: GROUPS.legacy, to: GROUPS.folia },
  { name: "Fabric", from: GROUPS.fabric, to: GROUPS.neoforge },
  { name: "NeoForge", from: GROUPS.neoforge, to: GROUPS.folia },
] as const;
// A portal's surface is in the middle of its block, so whoever stands this far into the block does not touch it yet.
const BEFORE_IT = 0.075;
// How far in front of it somebody may be put back: a step or two, more when their packets came late.
const BACK_WITHIN = 4;

/** Has [player] walk towards the far end of [strip], through whatever stands on it, until the walk is ended. */
function walkOn(player: Player, strip: Strip) {
  const walking = new AbortController();
  const walk = walkTo(
    player,
    strip.x + STRIP_LENGTH - 2,
    strip.z,
    walking.signal,
  ).then(
    () => undefined,
    (error: Error) => error,
  );
  return {
    /** Why they did not get there; undefined when they did. */
    end: () => {
      walking.abort();
      return walk;
    },
  };
}

const CLOSED = /That server is in maintenance, so you stay here/;

/** An admin on the group [from] who may make portals, until [t] ends. */
async function painter(t: TestContext, from: string): Promise<Player> {
  const { api, target } = context;
  const version = from === GROUPS.legacy ? LEGACY_VERSION : STEADY_VERSION;
  const admin = await join(target, playerName("gate"), version);
  playersOf(t).push(admin);
  await giveRank(t, api, admin.name, {
    id: playerName("e2e"),
    permissions: ADMIN,
  });
  await moveTo(api, admin.name, from);
  return admin;
}

/** A group in maintenance, which takes nobody and runs no server, until [t] ends. */
async function closedGroup(t: TestContext): Promise<string> {
  const { api } = context;
  const group = singleServer(
    `closed-${playerName("")}`,
    "paper-26.3",
    "1536Mi",
  );
  const settings = { ...group.settings, maintenance: true };
  expectStatus(
    await groupCreate({ ...group, settings }, api),
    201,
    `Creating group ${group.id}`,
  );
  t.after(async () =>
    expectStatus(
      await groupDelete(group.id, api),
      202,
      `Deleting group ${group.id}`,
    ),
  );
  return group.id;
}

for (const { name, from, to } of SERVERS) {
  test(`an admin on ${name} paints a round nether portal and a round end portal, which take them to another server`, async (t) => {
    const { api } = context;
    const admin = await painter(t, from);
    for (const kind of ["nether", "end"] as const) {
      await moveTo(api, admin.name, from);
      const strip = await standOnStrip(api, admin, STRIP_LENGTH);
      const place = roundPortal(kind, strip);
      await paint(admin, kind, place);
      const portal = { name: playerName(kind), from, to };
      await withPainted(api, admin, portal, async (saved) => {
        assert.deepEqual(saved.place, place);
        assert.equal(saved.settings.targetGroupId, to);
        assert.ok(showsPortal(admin, place), "the saved portal shows");
        const walk = walkOn(admin, strip);
        try {
          await arrival(api, admin.name, to);
        } catch (error) {
          throw new Error(
            `The ${kind} portal moved nobody; the walk: ${await walk.end()}`,
            { cause: error },
          );
        }
        await walk.end();
      });
    }
  });

  test(`one click on ${name} takes an end portal that stands in the world, which then leads nobody to the End`, async (t) => {
    const { api } = context;
    const closed = await closedGroup(t);
    const admin = await painter(t, from);
    const strip = await standOnStrip(api, admin, STRIP_LENGTH);
    await withEndPortal(api, admin, strip, async (place) => {
      await takeOver(admin, place);
      const portal = { name: playerName("taken"), from, to: closed };
      await withPainted(api, admin, portal, async (saved) => {
        assert.deepEqual(saved.place, place);
        const walk = walkOn(admin, strip);
        const refusals = () =>
          admin.messages.filter((text) => CLOSED.test(text)).length;
        await eventually(`${admin.name} to be refused twice`, () =>
          refusals() > 1 ? true : undefined,
        );
        assert.ok(await walk.end(), `${admin.name} got past the closed portal`);
        assert.doesNotMatch(admin.bot.game.dimension, /end/);
        assert.equal(await groupOf(api, admin.name), from);
      });
    });
  });
}

test("a portal shows to everybody, and puts back in front of it whom the other group takes nobody of", async (t) => {
  const { api, target } = context;
  const from = GROUPS.fabric;
  const closed = await closedGroup(t);
  const admin = await painter(t, from);
  const visitor = await join(target, playerName("visit"));
  playersOf(t).push(visitor);
  await moveTo(api, visitor.name, from);
  visitor.bot.chat("/ogcloud portal wand nether");
  await message(visitor, /You may not do that/);

  const strip = await standOnStrip(api, admin, STRIP_LENGTH);
  const place = roundPortal("nether", strip);
  await paint(admin, "nether", place);
  await eventually(`${visitor.name} to stand on the strip`, async () => {
    const { x, y, z } = strip;
    await runBeside(api, visitor.name, `tp ${visitor.name} ${x} ${y} ${z}`);
    const { position } = visitor.bot.entity;
    const farEnd = visitor.bot.blockAt(
      position.offset(STRIP_LENGTH - 2, -1, 0),
    );
    return position.y === y && farEnd?.boundingBox === "block"
      ? true
      : undefined;
  });
  assert.ok(
    showsNoPortal(visitor, place),
    "a drawing shows to nobody but its painter",
  );
  const portal = { name: playerName("closed"), from, to: closed };
  await withPainted(api, admin, portal, async () => {
    await eventually(`${visitor.name} to see the portal`, () =>
      showsPortal(visitor, place) ? true : undefined,
    );
    let putBack: number | undefined;
    visitor.bot.on("forcedMove", () => {
      putBack ??= visitor.bot.entity.position.x;
    });
    const walk = walkOn(visitor, strip);
    await message(visitor, CLOSED);
    assert.ok(await walk.end(), `${visitor.name} got past the closed portal`);
    assert.ok(
      putBack !== undefined &&
        putBack < place.x + BEFORE_IT &&
        putBack > place.x - BACK_WITHIN,
      `${visitor.name} was put back to ${putBack}, the portal is at ${place.x}`,
    );
    assert.equal(await groupOf(api, visitor.name), from);
  });
  await eventually(`the deleted portal to go for ${visitor.name}`, () =>
    showsNoPortal(visitor, place) ? true : undefined,
  );
});

test("/hub, /leave and /l bring a player to the default group from any other", async (t) => {
  const { api, target } = context;
  const player = await join(target, playerName("hub"));
  playersOf(t).push(player);
  for (const [from, command] of [
    [GROUPS.legacy, "/hub"],
    [GROUPS.fabric, "/l"],
  ] as const) {
    await moveTo(api, player.name, from);
    player.bot.chat(command);
    await arrival(api, player.name, GROUPS.lobby);
  }
  player.bot.chat("/leave");
  await message(player, /You are there already/);
});
