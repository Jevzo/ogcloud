import assert from "node:assert/strict";
import { test } from "node:test";
import {
  ApiError,
  caseClose,
  caseComment,
  caseDelete,
  caseDeleteFile,
  caseGet,
  caseTake,
  punishmentCreate,
  punishmentList,
} from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import { join, leave, message } from "../bots.ts";
import {
  addFile,
  bytesOf,
  openCaseAbout,
  picture,
  viewFile,
} from "../cases.ts";
import {
  giveRank,
  meet,
  onlinePlayer,
  playerName,
  playerOn,
  playersOf,
  scenario,
} from "../suite.ts";
import { eventually } from "../wait.ts";

// Reports by players, and the cases they become, in game and through the dashboard's API (D-0363, D-0365).
const { context } = scenario();

const HOUR = 3600;

const read = async (id: string) =>
  expectStatus(await caseGet(id, context.api), 200, "Reading the case");

test("reports become one case with the chat before them, which a moderator works on in game", async (t) => {
  const moderator = await playerOn(t, context, "mod");
  const loud = await playerOn(t, context, "loud");
  // Whom the reports are about is of the team as well, and must not hear of them all the same.
  for (const { name } of [moderator, loud]) {
    await giveRank(t, context.api, name, {
      id: playerName("e2e"),
      permissions: { "ogcloud.mod.reports": "Work on reports" },
    });
  }
  const reporter = await playerOn(t, context, "rep");
  const witness = await playerOn(t, context, "wit");
  for (const other of [moderator, reporter, witness]) {
    await meet(context.api, other, loud);
  }

  const said = playerName("say");
  const whispered = playerName("tell");
  const aside = playerName("aside");
  loud.bot.chat(said);
  loud.bot.chat(`/msg ${reporter.name} ${whispered}`);
  await message(reporter, new RegExp(said));
  await message(reporter, new RegExp(whispered));
  // The proxy looks at no command that follows another within 50 ms.
  loud.bot.chat(`/msg ${moderator.name} ${aside}`);
  await message(moderator, new RegExp(aside));
  // The rank reaches the proxy a moment later, and only then does it tell of reports.
  for (const { name, bot, messages } of [moderator, loud]) {
    await eventually(`${name} to be shown the cases`, () => {
      const shown = messages.find((text) =>
        /No case waits|Cases \(/.test(text),
      );
      if (shown === undefined) bot.chat("/ogcloud reports");
      return shown;
    });
  }
  const before = loud.messages.length;

  reporter.bot.chat(`/report ${loud.name}`);
  await message(reporter, /- Spam/);
  reporter.bot.chat(`/report ${loud.name} spam`);
  await message(reporter, new RegExp(`knows about ${loud.name}`));
  const told = await message(
    moderator,
    new RegExp(`${reporter.name} reported ${loud.name}: Spam #(\\d+)`),
  );
  const number = Number(told[1]);
  reporter.bot.chat(`/report ${loud.name} spam`);
  await message(reporter, /you reported them for that already/);
  witness.bot.chat(`/report ${loud.name} insults`);
  await message(moderator, /Insults #\d+ \(2 reports\)/);

  const { id, ...open } = await openCaseAbout(context.api, loud.uuid);
  assert.equal(open.number, number);
  assert.deepEqual(open.reasons, ["Spam", "Insults"]);
  const { chat } = await eventually("the chat to be collected", async () => {
    const details = await read(id);
    return details.chatPending ? undefined : details;
  });
  const lineOf = (text: string) => chat.find((line) => line.text === text);
  assert.equal(lineOf(said)?.recipientName, null);
  assert.equal(lineOf(whispered)?.recipientName, reporter.name);
  assert.equal(lineOf(aside), undefined, "A private message to somebody else");

  moderator.bot.chat(`/ogcloud reports take ${number}`);
  await message(moderator, new RegExp(`works on case #${number}`));
  assert.equal((await read(id)).case.holder?.name, moderator.name);
  leave(witness);
  await eventually(`${witness.name} to be offline`, async () =>
    (await onlinePlayer(context.api, witness.name)) === undefined
      ? true
      : undefined,
  );
  moderator.bot.chat(`/ogcloud reports close ${number} handled`);
  await message(moderator, new RegExp(`#${number} .* is closed: handled`));
  const ended = new RegExp(`Your report about ${loud.name} was handled`);
  await message(reporter, ended);
  const back = await join(context.target, witness.name);
  playersOf(t).push(back);
  await message(back, ended);
  assert.deepEqual(
    loud.messages.slice(before).filter((text) => /report|case #/i.test(text)),
    [],
    "Nobody hears of reports about themselves",
  );
});

test("a case is taken, discussed, punished for, closed and deleted from the dashboard", async (t) => {
  const player = await playerOn(t, context, "loud");
  const reporter = await playerOn(t, context, "rep");
  reporter.bot.chat(`/report ${player.name} Griefing`);
  await message(reporter, new RegExp(`knows about ${player.name}`));
  const { id } = await openCaseAbout(context.api, player.uuid);

  const taken = expectStatus(
    await caseTake(id, context.api),
    200,
    "Taking the case",
  );
  assert.ok(taken.mine);
  const text = "Saw it myself";
  expectStatus(
    await caseComment(id, { text }, context.api),
    201,
    "Writing a comment",
  );
  const { api, target } = context;
  const seen = picture();
  const kept = await addFile(api, id, "bridge.png", seen);
  const other = await addFile(api, id, "other.png", picture());
  expectStatus(
    await caseDeleteFile(id, other.id, api),
    204,
    "Deleting a file of the case",
  );
  assert.deepEqual((await read(id)).files, [kept]);
  const whole = await viewFile(target, api, id, kept.id);
  assert.equal(whole.headers.get("content-type"), "image/png");
  assert.ok(seen.equals(await bytesOf(whole)), "The picture as it was added");
  const part = await viewFile(target, api, id, kept.id, {
    Range: "bytes=8-107",
  });
  assert.equal(part.status, 206);
  assert.ok(seen.subarray(8, 108).equals(await bytesOf(part)));
  assert.equal((await viewFile(target, api, id, other.id)).status, 404);
  const custom = {
    kind: "MUTE",
    reason: playerName("grief"),
    durationSeconds: HOUR,
  } as const;
  const punishment = expectStatus(
    await punishmentCreate(player.uuid, { custom }, context.api),
    201,
    "Punishing for the case",
  );
  assert.equal(punishment.caseId, id);
  expectStatus(
    await caseClose(id, { outcome: "PUNISHED" }, context.api),
    200,
    "Closing the case",
  );
  await message(reporter, /was handled/);
  const closed = await read(id);
  assert.equal(closed.case.outcome, "PUNISHED");
  assert.deepEqual(
    closed.comments.map((comment) => comment.text),
    [text],
  );

  expectStatus(await caseDelete(id, context.api), 204, "Deleting the case");
  await assert.rejects(
    caseGet(id, context.api),
    (error: unknown) => error instanceof ApiError && error.status === 404,
  );
  const { items } = expectStatus(
    await punishmentList({ playerUuid: player.uuid }, context.api),
    200,
    "Listing the punishments",
  );
  assert.deepEqual(
    items.map((left) => [left.reason, left.caseId]),
    [[custom.reason, null]],
  );
});
