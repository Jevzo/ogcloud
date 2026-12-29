import assert from "node:assert/strict";
import { type TestContext, test } from "node:test";
import {
  type CustomPunishment,
  type PunishmentStep,
  type PunishmentView,
  playerTransfer,
  punishmentCreate,
  punishmentLift,
  punishmentList,
  punishmentShorten,
  punishmentTemplateCreate,
  punishmentTemplateDelete,
} from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import {
  expectRefusal,
  join,
  LEGACY_VERSION,
  message,
  type Player,
  STEADY_VERSION,
} from "../bots.ts";
import { GROUPS } from "../seed.ts";
import {
  giveRank,
  moveTo,
  onlinePlayer,
  playerName,
  playersOf,
  runBeside,
  scenario,
} from "../suite.ts";
import { eventually } from "../wait.ts";
import {
  nameAtAnvil,
  watchThings,
  writeInBook,
  writeOnSign,
} from "../writing.ts";

// Mutes, kicks and bans (D-0364), from the dashboard's API and in game.
const { context } = scenario();

const HOUR = 3600;
const DAY = 24 * HOUR;

const SERVERS = [
  { name: "Paper", group: GROUPS.lobby },
  { name: "Folia", group: GROUPS.folia },
  { name: "PandaSpigot", group: GROUPS.legacy },
  { name: "Fabric", group: GROUPS.fabric },
  { name: "NeoForge", group: GROUPS.neoforge },
] as const;

interface Someone extends Player {
  readonly uuid: string;
}

/** A bot on [group], until [t] ends, and its uuid. */
async function playerOn(
  t: TestContext,
  prefix: string,
  group: string = GROUPS.lobby,
): Promise<Someone> {
  const version = group === GROUPS.legacy ? LEGACY_VERSION : STEADY_VERSION;
  const player = await join(context.target, playerName(prefix), version);
  playersOf(t).push(player);
  if (group !== GROUPS.lobby) await moveTo(context.api, player.name, group);
  const { uuid } = await eventually(`${player.name} to be online`, () =>
    onlinePlayer(context.api, player.name),
  );
  return { ...player, uuid };
}

/** Brings [player] to the server [other] is on, as their group may have several. */
async function meet(player: Someone, other: Player): Promise<void> {
  const serverOf = async ({ name }: Player) =>
    (await onlinePlayer(context.api, name))?.session.serverId ?? undefined;
  const serverId = await eventually(`${other.name} to be on a server`, () =>
    serverOf(other),
  );
  if ((await serverOf(player)) === serverId) return;
  expectStatus(
    await playerTransfer(player.uuid, { serverId }, context.api),
    202,
    `Moving ${player.name} to ${other.name}`,
  );
  await eventually(`${player.name} to be beside ${other.name}`, async () =>
    (await serverOf(player)) === serverId ? true : undefined,
  );
}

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

/** The player's punishments, the newest first. */
const historyOf = async (uuid: string): Promise<PunishmentView[]> =>
  expectStatus(
    await punishmentList({ playerUuid: uuid }, context.api),
    200,
    "Listing the punishments",
  ).items;

for (const { name, group } of SERVERS) {
  test(`a muted player writes nowhere on ${name} and stays there`, async (t) => {
    const reader = await playerOn(t, "read", group);
    const writer = await playerOn(t, "mute", group);
    await meet(writer, reader);
    const console = (command: string) =>
      runBeside(context.api, writer.name, command);
    const reason = playerName("quiet");
    const words = playerName("w");
    const isShown = watchThings(writer);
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

    const chat = (line: string) => async () => writer.bot.chat(line);
    const ways: Record<string, () => Promise<void>> = {
      chat: chat(words),
      "/msg": chat(`/msg ${reader.name} ${words}`),
      "/me": chat(`/me ${words}`),
      "a book": () => writeInBook(writer, console, words),
      // 1.8 opens a sign only for whoever placed it, and the bots cannot work its anvils.
      ...(group === GROUPS.legacy
        ? {}
        : {
            "a sign": () => writeOnSign(writer, console, words),
            "an anvil": () => nameAtAnvil(writer, console, words),
          }),
    };
    for (const [way, write] of Object.entries(ways)) {
      const before = told();
      await Promise.race([
        eventually(`${way} to be refused`, () =>
          told() > before ? true : undefined,
        ),
        // What was refused is waited for in vain; one that fails before says why nothing was refused.
        write().then(() => new Promise(() => {})),
      ]);
    }

    await lift(writer.uuid, "MUTE");
    await message(writer, /You can write again/);
    const free = playerName("free");
    writer.bot.chat(free);
    await message(reader, new RegExp(free));
    await writeInBook(writer, console, free);
    assert.ok(isShown(free), "A book that may be written shows its text");
    assert.ok(!isShown(words), "No sign, book or sword bears the words");
    assert.deepEqual(
      reader.messages.filter((text) => text.includes(words)),
      [],
    );
  });
}

test("a banned player leaves at once, reads why at the door, and is back once it is lifted", async (t) => {
  const player = await playerOn(t, "ban");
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

/** A template for mutes that lasts longer each time, until [t] ends; returns its name. */
async function muteTemplate(
  t: TestContext,
  steps: PunishmentStep[],
): Promise<string> {
  const name = `Noise ${playerName("")}`;
  const { id } = expectStatus(
    await punishmentTemplateCreate(
      { settings: { name, kind: "MUTE", message: null, steps } },
      context.api,
    ),
    201,
    `Creating the template ${name}`,
  );
  t.after(async () =>
    expectStatus(
      await punishmentTemplateDelete(id, context.api),
      204,
      `Deleting the template ${name}`,
    ),
  );
  return name;
}

test("a moderator punishes by a template in game, once at a time and longer the second time, and lifts it", async (t) => {
  const template = await muteTemplate(t, [
    { durationSeconds: HOUR },
    { durationSeconds: DAY },
  ]);
  const moderator = await playerOn(t, "mod");
  await giveRank(t, context.api, moderator.name, {
    id: playerName("e2e"),
    permissions: {
      "ogcloud.mod.mute": "Mute players",
      "ogcloud.mod.lift": "Lift it again",
      "ogcloud.mod.history": "See what was",
    },
  });
  const player = await playerOn(t, "loud");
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
  const moderator = await playerOn(t, "mod");
  await giveRank(t, context.api, moderator.name, {
    id: playerName("e2e"),
    permissions: {
      "ogcloud.mod.kick": "Kick players",
      "ogcloud.mod.custom": "With a reason of their own",
    },
  });
  const boss = await playerOn(t, "boss");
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
