import assert from "node:assert/strict";
import { test } from "node:test";
import { caseGet } from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import { message, type Player } from "../bots.ts";
import { openCaseAbout } from "../cases.ts";
import { chatRule, muteTemplate, punishmentsOf } from "../moderation.ts";
import { BACKENDS, GROUPS } from "../seed.ts";
import { meet, playerName, playerOn, runBeside, scenario } from "../suite.ts";
import { eventually } from "../wait.ts";
import { expectRefusedEverywhere, expectWritable } from "../writing.ts";

// What the chat rules hold back, and what it costs whoever keeps trying (D-0366).
const { context } = scenario();

const HOUR = 3600;

const heard = ({ messages }: Player, text: string) =>
  messages.filter((line) => line.includes(text)).length;

/** Writes what the newest rule looks for, as [text] gives it each time, until the player's server knows the rule. */
const knowsRule = (player: Player, text: () => string, refusal: string) =>
  eventually(`${player.name}'s server to know the rule`, () => {
    if (heard(player, refusal) > 0) return true;
    player.bot.chat(text());
    return undefined;
  });

for (const { name, group } of BACKENDS) {
  test(`what a rule looks for can be written nowhere on ${name}`, async (t) => {
    const reader = await playerOn(t, context, "read", group);
    const writer = await playerOn(t, context, "rude", group);
    await meet(context.api, writer, reader);
    const players = {
      writer,
      reader,
      run: (command: string) => runBeside(context.api, writer.name, command),
    };
    // Until the server knows the rule, everybody reads the first word.
    const [first, words] = [playerName("f"), playerName("w")];
    const refusalOf = (word: string) => `You cannot write '${word}' here`;
    await chatRule(t, context.api, { kind: "WORDS", words: [first, words] });
    await knowsRule(writer, () => first, refusalOf(first));

    await expectRefusedEverywhere({
      ...players,
      words,
      told: () => heard(writer, refusalOf(words)),
      legacy: group === GROUPS.legacy,
    });
    await expectWritable(players, playerName("free"));
  });
}

test("links, repetitions and capitals are held back, also in private", async (t) => {
  const reader = await playerOn(t, context, "read");
  const writer = await playerOn(t, context, "rude");
  await meet(context.api, writer, reader);
  await chatRule(t, context.api, {
    kind: "LINKS",
    allowedAddresses: ["example.com"],
  });
  await chatRule(t, context.api, { kind: "REPEATS", repeatSeconds: 300 });
  await chatRule(t, context.api, {
    kind: "CAPITALS",
    capitalPercent: 70,
    capitalLetters: 8,
  });
  const shout = () => `LISTEN TO ME ${playerName("")}`.toUpperCase();
  const loud = "too many capital letters";
  await knowsRule(writer, shout, loud);

  const elsewhere = `www.${playerName("x")}.org`;
  writer.bot.chat(`see ${elsewhere}`);
  await message(writer, new RegExp(`links here, such as ${elsewhere}`));
  const here = `see docs.example.com/${playerName("p")}`;
  writer.bot.chat(here);
  await message(reader, new RegExp(here));
  writer.bot.chat(here);
  await message(writer, /You wrote the same a moment ago/);
  assert.equal(heard(reader, here), 1);

  const before = heard(writer, loud);
  const shouted = shout();
  writer.bot.chat(`/msg ${reader.name} ${shouted}`);
  await eventually("a shouted message to be refused", () =>
    heard(writer, loud) > before ? true : undefined,
  );
  // To somebody else the same is no repetition.
  writer.bot.chat(`/msg ${reader.name} ${here}`);
  await eventually("the private message to arrive", () =>
    heard(reader, here) === 2 ? true : undefined,
  );
  for (const text of [shouted, elsewhere]) assert.equal(heard(reader, text), 0);
});

test("whoever keeps trying is punished by the rule's template, and a case says what for", async (t) => {
  const template = await muteTemplate(t, context.api, [
    { durationSeconds: HOUR },
  ]);
  const word = playerName("w");
  const rule = await chatRule(t, context.api, {
    kind: "WORDS",
    words: [word],
    punishment: { templateId: template.id, hits: 3, withinMinutes: 10 },
  });
  const player = await playerOn(t, context, "rude");
  await knowsRule(player, () => word, "You cannot write");
  for (const text of [`you ${word}`, `such a ${word}`]) player.bot.chat(text);

  await message(player, new RegExp(template.name));
  const [mute, ...others] = await punishmentsOf(context.api, player.uuid);
  assert.deepEqual(others, []);
  assert.equal(mute?.reason, template.name);
  assert.equal(mute?.issuedBy.name, "Chat filter");
  const { id } = await openCaseAbout(context.api, player.uuid);
  assert.equal(mute?.caseId, id);
  const { reports } = expectStatus(
    await caseGet(id, context.api),
    200,
    "Reading the case",
  );
  assert.equal(reports.length, 1);
  assert.equal(reports[0]?.reason, rule);
  assert.equal(reports[0]?.reporterName ?? null, null);
  assert.match(reports[0]?.heldBack ?? "", new RegExp(word));
});
