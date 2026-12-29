import assert from "node:assert/strict";
import { type TestContext, test } from "node:test";
import { ApiError, caseDelete, caseJoin, caseList } from "@ogcloud/api-client";
import { linkedUser } from "../accounts.ts";
import { expectStatus } from "../api.ts";
import { message, type Player } from "../bots.ts";
import { GROUPS } from "../seed.ts";
import {
  giveRank,
  meet,
  onlinePlayer,
  playerName,
  playerOn,
  type Someone,
  scenario,
} from "../suite.ts";
import { eventually } from "../wait.ts";

// Moderators who hide and join a reported player (D-0363): on every platform nobody else gets a single packet about
// them, whether they were there before or come later.
const { context } = scenario();

const PLATFORMS = [
  { name: "Paper", group: GROUPS.lobby },
  { name: "PandaSpigot", group: GROUPS.legacy },
  { name: "Folia", group: GROUPS.folia },
  { name: "Fabric", group: GROUPS.fabric },
  { name: "NeoForge", group: GROUPS.neoforge },
] as const;
const BESIDE = 2;

/**
 * What [player] hears of [other] from now on, by packet: their name, their UUID or their number on the server, by which
 * packets tell of moves and swings. Chunks are left out: they are large and name nobody.
 */
function heardBy(player: Player, other: Someone): ReadonlySet<string> {
  const heard = new Set<string>();
  const { id } = other.bot.entity;
  player.bot._client.on("packet", (data: unknown, { name }) => {
    if (/chunk|^map/.test(name)) return;
    const text = JSON.stringify(data, (key, value) => {
      if (
        /^(entityIds?|passengers)$/.test(key) &&
        [value].flat().includes(id)
      ) {
        heard.add(name);
      }
      return typeof value === "bigint" ? String(value) : value;
    });
    if (text?.includes(other.name) || text?.includes(other.uuid)) {
      heard.add(name);
    }
  });
  return heard;
}

const lists = (viewer: Player, { name }: Player) =>
  viewer.bot.players[name] !== undefined;

const figureOf = (viewer: Player, { name }: Player) =>
  Object.values(viewer.bot.entities).find(({ username }) => username === name);

const untilGone = (viewer: Player, player: Player) =>
  eventually(`${player.name} to be gone for ${viewer.name}`, () =>
    lists(viewer, player) || figureOf(viewer, player) ? undefined : true,
  );

const untilShown = (viewer: Player, player: Player) =>
  eventually(`${viewer.name} to see ${player.name}`, () =>
    lists(viewer, player) ? figureOf(viewer, player) : undefined,
  );

/** Somebody of the team, who may hide, and somebody they were reported for with [early], who sees them both. */
async function reported(t: TestContext, group: string) {
  const moderator = await playerOn(t, context, "mod");
  await giveRank(t, context.api, moderator.name, {
    id: playerName("e2e"),
    permissions: {
      "ogcloud.mod.reports": "Work on reports",
      "ogcloud.mod.vanish": "Hide",
    },
  });
  const loud = await playerOn(t, context, "loud", group);
  const early = await playerOn(t, context, "early", group);
  await meet(context.api, early, loud);
  early.bot.chat(`/report ${loud.name} Spam`);
  await message(early, new RegExp(`knows about ${loud.name}`));
  const { items } = expectStatus(
    await caseList({ playerUuid: loud.uuid }, context.api),
    200,
    "Listing the cases",
  );
  const [found] = items;
  assert.ok(found, "The report became a case");
  t.after(() => caseDelete(found.id, context.api));
  return { moderator, loud, early, found };
}

const untilTogether = (moderator: Player, loud: Player) =>
  eventually(`${moderator.name} to stand beside ${loud.name}`, async () => {
    const [here, there] = await Promise.all(
      [moderator, loud].map(({ name }) => onlinePlayer(context.api, name)),
    );
    const { serverId } = there?.session ?? {};
    if (serverId == null || here?.session.serverId !== serverId) return;
    const apart = moderator.bot.entity.position.distanceTo(
      loud.bot.entity.position,
    );
    return apart <= BESIDE ? true : undefined;
  });

for (const { name, group } of PLATFORMS) {
  test(`a moderator joins a reported player on ${name}, and only the team can tell`, async (t) => {
    const { moderator, loud, early, found } = await reported(t, group);
    // The rank reaches the proxy a moment later, and only then may they.
    await eventually(`${moderator.name} to go to ${loud.name}`, () => {
      const going = moderator.messages.some((text) =>
        text.includes(`You go to ${loud.name}`),
      );
      if (!going) moderator.bot.chat(`/ogcloud reports join ${found.number}`);
      return going ? true : undefined;
    });
    await untilTogether(moderator, loud);
    await untilGone(early, moderator);
    const beforehand = heardBy(early, moderator);
    const elsewhere = group === GROUPS.lobby ? GROUPS.folia : GROUPS.lobby;
    const late = await playerOn(t, context, "late", elsewhere);
    const afterwards = heardBy(late, moderator);
    await meet(context.api, late, loud);
    await untilShown(late, loud);
    await untilShown(moderator, late);
    moderator.bot.swingArm("right");
    // Whatever the swing sends came before this line, which everybody there reads.
    const said = playerName("say");
    loud.bot.chat(said);
    for (const viewer of [early, late]) await message(viewer, new RegExp(said));
    assert.deepEqual([...beforehand], []);
    assert.deepEqual([...afterwards], []);

    moderator.bot.chat("/ogcloud vanish");
    await message(moderator, /Everybody sees you again/);
    for (const viewer of [early, late]) await untilShown(viewer, moderator);
    moderator.bot.chat("/ogcloud vanish");
    for (const viewer of [early, late]) await untilGone(viewer, moderator);
  });
}

test("a case in the dashboard brings one's own Minecraft account to the player", async (t) => {
  const { moderator, loud, early, found } = await reported(t, GROUPS.fabric);
  const { id } = found;
  await assert.rejects(
    caseJoin(id, context.api),
    (error: unknown) => error instanceof ApiError && error.status === 409,
    "A machine has no Minecraft account",
  );
  const user = await linkedUser(t, context, moderator, "moderator");

  expectStatus(await caseJoin(id, user), 202, "Joining the player");

  await untilTogether(moderator, loud);
  await untilGone(early, moderator);
});
