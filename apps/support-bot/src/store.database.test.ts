import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";
import { after, before, test } from "node:test";
import { setTimeout as pause } from "node:timers/promises";
import { Pool } from "pg";
import { agreementText } from "./agreement.ts";
import { PostgresStore } from "./store.ts";

const docker = (...args: string[]) =>
  execFileSync("docker", args, { encoding: "utf8" }).trim();
const image = /^postgres=(.+)$/m.exec(
  readFileSync(
    new URL("../../../testing/images.properties", import.meta.url),
    "utf8",
  ),
)?.[1];

let container: string;
let pool: Pool;
let store: PostgresStore;

before(async () => {
  assert.ok(image, "testing/images.properties names no postgres");
  container = docker(
    ...["run", "--detach", "--rm", "--publish", "127.0.0.1::5432"],
    ...["--env", "POSTGRES_PASSWORD=test", image],
  );
  const [, port] = docker("port", container, "5432").split(":");
  pool = new Pool({
    host: "127.0.0.1",
    port: Number(port),
    user: "postgres",
    password: "test",
  });
  // While the image prepares itself, connections break off.
  pool.on("error", () => {});
  store = new PostgresStore(pool);
  for (let tries = 1; ; tries++)
    try {
      await pool.query("select 1");
      break;
    } catch (error) {
      if (tries === 120) throw error;
      await pause(500);
    }
  await store.migrate();
});

after(async () => {
  await pool?.end();
  if (container) docker("stop", container);
});

const form = {
  authorId: "author",
  subject: "It's broken; drop table tickets",
  release: "",
  text: "",
};
const at = (time: string) => new Date(time);

test("every step runs once, also when two bots start together", async () => {
  await Promise.all([store.migrate(), store.migrate()]);
  const { rows } = await pool.query("select step from migrations");
  assert.deepEqual(rows, [{ step: 0 }, { step: 1 }]);
});

test("what an admin chose last counts", async () => {
  const settings = {
    supportRoleId: "1",
    contributorRoleId: "2",
    ticketChannelId: "3",
    teamChannelId: "4",
    agreementChannelId: "5",
    changelogChannelId: undefined,
    panelMessageId: "6",
  };
  assert.equal(await store.settings(), undefined);
  await store.saveSettings(settings);
  assert.deepEqual(await store.settings(), settings);
  const last = { ...settings, teamChannelId: "7", changelogChannelId: "8" };
  await store.saveSettings(last);
  assert.deepEqual(await store.settings(), last);
});

test("the store remembers up to when releases were posted", async () => {
  assert.equal(await store.postedUntil(), undefined);
  await store.setPostedUntil(at("2027-01-01T10:00:00Z"));
  await store.setPostedUntil(at("2027-01-02T10:00:00Z"));
  assert.deepEqual(await store.postedUntil(), at("2027-01-02T10:00:00Z"));
});

test("a ticket goes its way", async () => {
  const added = await store.add(form, at("2026-01-01T10:00:00Z"));
  await store.setThread(added.id, "thread");
  await store.setTeamPost(added.id, { channelId: "team", messageId: "post" });
  const other = await store.add(
    { ...form, authorId: "other" },
    at("2026-01-01T09:00:00Z"),
  );

  assert.deepEqual(
    (await store.openOnes()).map(({ id }) => id),
    [other.id, added.id],
  );
  assert.equal((await store.openOnes("author")).length, 1);
  const taken = await Promise.all([
    store.take(added.id, "a"),
    store.take(added.id, "b"),
  ]);
  assert.deepEqual(taken.toSorted(), [false, true]);

  await store.close(added.id, at("2026-01-02T10:00:00Z"));
  assert.deepEqual(await store.ofThread("thread"), {
    ...added,
    threadId: "thread",
    teamPost: { channelId: "team", messageId: "post" },
    takenBy: taken[0] ? "a" : "b",
    closed: true,
  });

  await store.close(other.id, at("2027-01-01T10:00:00Z"));
  assert.equal(await store.take(other.id, "a"), false);

  await store.remove(other.id);
  assert.deepEqual(await store.openOnes(), []);
  await store.forgetClosedBefore(at("2026-01-02T10:00:00Z"));
  assert.ok(await store.find(added.id));
  await store.forgetClosedBefore(at("2026-01-02T10:00:01Z"));
  assert.equal(await store.find(added.id), undefined);
});

test("an agreement keeps the text it was about, and the newest one counts", async () => {
  const given = {
    discordId: "1",
    discordName: "rita",
    realName: "Rita Example",
    githubId: 7_000_000_000,
    githubName: "Rita",
    acceptedAt: at("2026-01-01T10:00:00Z"),
  };
  const old = agreementText("Version 1\nold");
  const first = await store.save(given, old);
  await store.save({ ...given, discordId: "2", githubId: 8 }, old);
  assert.deepEqual(await store.ofGithubUser(7_000_000_000), [first]);
  assert.deepEqual(await store.ofGithubUser(9), []);

  const newer = agreementText("Version 2\nnew");
  const second = await store.save(given, newer);
  await store.posted(second.id, "post");

  assert.deepEqual(await store.ofDiscordUser("1"), {
    ...given,
    id: second.id,
    version: 2,
    textSha256: newer.sha256,
    messageId: "post",
  });
  assert.equal(await store.ofDiscordUser("3"), undefined);
  const { rows } = await pool.query(
    "select text from agreements join agreement_texts on text_sha256 = sha256 where id = $1",
    [first.id],
  );
  assert.deepEqual(rows, [{ text: "Version 1\nold" }]);
});
