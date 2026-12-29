import assert from "node:assert/strict";
import { test } from "node:test";
import {
  type CustomPunishment,
  type PunishmentView,
  punishmentCreate,
  punishmentLift,
  punishmentShorten,
  secondAccountList,
} from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import { expectRefusal, join, message } from "../bots.ts";
import { muteTemplate, punishmentsOf } from "../moderation.ts";
import { BACKENDS, GROUPS } from "../seed.ts";
import {
  giveRank,
  meet,
  playerName,
  playerOn,
  playersOf,
  runBeside,
  scenario,
} from "../suite.ts";
import { eventually } from "../wait.ts";
import { expectRefusedEverywhere, expectWritable } from "../writing.ts";

// Mutes, kicks and bans (D-0364), from the dashboard's API and in game.
const { context } = scenario();

const HOUR = 3600;
const DAY = 24 * HOUR;

async function punish(
  uuid: string,
  custom: CustomPunishment,
): Promise<PunishmentView> {
  return expectStatus(
    await punishmentCreate(uuid, { custom }, context.api),
    201,
    `A ${custom.kind} for ${custom.reason}`,
  );
}

const lift = async (uuid: string, kind: "MUTE" | "BAN") =>
  expectStatus(
    await punishmentLift(uuid, { kind }, context.api),
    204,
    `Lifting the ${kind}`,
  );

const historyOf = (uuid: string) => punishmentsOf(context.api, uuid);

for (const { name, group } of BACKENDS) {
  test(`a muted player writes nowhere on ${name} and stays there`, async (t) => {
    const reader = await playerOn(t, context, "read", group);
    const writer = await playerOn(t, context, "mute", group);
    await meet(context.api, writer, reader);
    const players = {
      writer,
      reader,
      run: (command: string) => runBeside(context.api, writer.name, command),
    };
    const reason = playerName("quiet");
    await punish(writer.uuid, {
      kind: "MUTE",
      reason,
      durationSeconds: 2 * HOUR,
    });
    const told = () =>
      writer.messages.filter((text) => text.includes(reason)).length;
    await eventually(`${writer.name} to hear of the mute`, () =>
      told() > 0 ? true : undefined,
    );

    // The proxy has told them; their server hears of it by itself.
    const heard = told();
    await eventually(`${writer.name}'s server to know of the mute`, () => {
      if (told() > heard) return true;
      writer.bot.chat("anybody?");
      return undefined;
    });

    await expectRefusedEverywhere({
      ...players,
      words: playerName("w"),
      told,
      legacy: group === GROUPS.legacy,
    });

    await lift(writer.uuid, "MUTE");
    await message(writer, /You can write again/);
    await expectWritable(players, playerName("free"));
  });
}

test("a banned player leaves at once, reads why at the door, and is back once it is lifted", async (t) => {
  const player = await playerOn(t, context, "ban");
  const reason = playerName("cheat");
  const { number } = await punish(player.uuid, {
    kind: "BAN",
    reason,
    durationSeconds: 2 * DAY,
  });

  const read = await eventually(
    `${player.name} to be disconnected`,
    player.kicked,
  );
  for (const part of [reason, "2 days", String(number)]) {
    assert.ok(read.includes(part), `"${part}" in ${read}`);
  }
  await expectRefusal(context.target, player.name, reason);

  await lift(player.uuid, "BAN");
  await eventually(`${player.name} to be let in`, async () => {
    const back = await join(context.target, player.name).catch(() => undefined);
    if (back !== undefined) playersOf(t).push(back);
    return back;
  });
  const [ban] = await historyOf(player.uuid);
  assert.equal(ban?.running, false);
  assert.notEqual(ban?.liftedAt, null);
});

test("whoever joins from a banned player's address is shown with them, until the ban is lifted", async (t) => {
  const banned = await playerOn(t, context, "alt1");
  const other = await playerOn(t, context, "alt2");
  const reason = playerName("alt");
  /** What is said of [name] beside the player [of]. */
  const beside = async (of: string, name: string) =>
    expectStatus(
      await secondAccountList(of, context.api),
      200,
      "Listing second accounts",
    ).find(({ playerName }) => playerName === name);

  assert.equal(await beside(other.uuid, banned.name), undefined);
  await punish(banned.uuid, { kind: "BAN", reason, durationSeconds: HOUR });

  assert.equal((await beside(other.uuid, banned.name))?.ban?.reason, reason);
  assert.equal((await beside(banned.uuid, other.name))?.ban, null);

  await lift(banned.uuid, "BAN");
  assert.equal(await beside(other.uuid, banned.name), undefined);
});

test("a moderator punishes by a template in game, once at a time and longer the second time, and lifts it", async (t) => {
  const { name: template } = await muteTemplate(t, context.api, [
    { durationSeconds: HOUR },
    { durationSeconds: DAY },
  ]);
  const moderator = await playerOn(t, context, "mod");
  await giveRank(t, context.api, moderator.name, {
    id: playerName("e2e"),
    permissions: {
      "ogcloud.mod.mute": "Mute players",
      "ogcloud.mod.lift": "Lift it again",
      "ogcloud.mod.history": "See what was",
    },
  });
  const player = await playerOn(t, context, "loud");
  const { name } = player;
  const reads = (text: string) =>
    message(moderator, new RegExp(text.replace(/[()]/g, "\\$&")));
  const punishByTemplate = () =>
    moderator.bot.chat(`/ogcloud punish ${name} ${template}`);

  // The rank and the template reach the proxy a moment later.
  await eventually(`${moderator.name} to be offered the template`, () => {
    const offered = moderator.messages.find((text) => text.includes(template));
    // Velocity passes a command on to the server when it follows another within 50 ms.
    if (offered === undefined) moderator.bot.chat(`/ogcloud punish ${name}`);
    return offered;
  });
  punishByTemplate();
  await reads(`Muted ${name} (1 hour): ${template}`);
  await message(player, new RegExp(template));

  punishByTemplate();
  await reads("that punishment still runs for them");
  const [first] = await historyOf(player.uuid);
  assert.ok(first, "The first punishment");
  const soon = new Date(Date.now() + 5_000).toISOString();
  expectStatus(
    await punishmentShorten(first.id, { endsAt: soon }, context.api),
    200,
    "Shortening the first punishment",
  );
  await eventually("the first punishment to be over", async () =>
    (await historyOf(player.uuid)).some(({ running }) => running)
      ? undefined
      : true,
  );

  punishByTemplate();
  await reads(`Muted ${name} (1 day): ${template}`);
  moderator.bot.chat(`/ogcloud lift ${name} mute`);
  await reads(`${name} can write again`);
  moderator.bot.chat(`/ogcloud history ${name}`);
  await reads(`mute (1 day): ${template} by ${moderator.name}, lifted`);

  const [second, ...earlier] = await historyOf(player.uuid);
  assert.deepEqual([...earlier.map(({ step }) => step), second?.step], [1, 2]);
  assert.equal(second?.issuedBy.name, moderator.name);
});

test("a protected player is punished by nobody without the right for it", async (t) => {
  const moderator = await playerOn(t, context, "mod");
  await giveRank(t, context.api, moderator.name, {
    id: playerName("e2e"),
    permissions: {
      "ogcloud.mod.kick": "Kick players",
      "ogcloud.mod.custom": "With a reason of their own",
    },
  });
  const boss = await playerOn(t, context, "boss");
  await giveRank(t, context.api, boss.name, {
    id: playerName("e2e"),
    permissions: { "ogcloud.mod.protected": "Not to be punished" },
  });

  await eventually(`${moderator.name} to be refused`, () => {
    moderator.bot.chat(`/ogcloud punish ${boss.name} kick bye`);
    return moderator.messages.find((text) =>
      text.includes("that player is protected"),
    );
  });

  assert.equal(boss.kicked(), undefined);
  assert.deepEqual(await historyOf(boss.uuid), []);
});
