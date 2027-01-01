import { readFileSync } from "node:fs";
import type { Server } from "node:http";
import { setTimeout as pause } from "node:timers/promises";
import { Client, Events, GatewayIntentBits, Options } from "discord.js";
import { Pool } from "pg";
import { agreementText, Contributors } from "./agreement.ts";
import { Changelog } from "./changelog.ts";
import { readConfig } from "./config.ts";
import { Bot } from "./discord/bot.ts";
import { commands } from "./discord/commands.ts";
import { Desk } from "./discord/desk.ts";
import { Docs } from "./docs.ts";
import { findGithubUser, findReleases } from "./github.ts";
import { Connection, serveHealth } from "./health.ts";
import { log } from "./log.ts";
import { PostgresStore } from "./store.ts";
import { Tickets } from "./tickets.ts";

const minute = 60_000;
const hour = 60 * minute;
/** Closed tickets say who asked for help and when, which nobody needs for long. */
const keepClosedTickets = 90 * 24 * hour;
/** The database beside the bot stops only after it, within the same 30 seconds. */
const longestGoodbye = 5_000;

const now = () => new Date();
const report = (problem: string, error: unknown) => log.error(problem, error);

const config = readConfig(process.env, (path) => readFileSync(path, "utf8"));
const pool = new Pool({ max: 5 });
// A connection that breaks while nobody uses it; the pool opens another one.
pool.on("error", (error) => log.error("a database connection broke", error));
const store = new PostgresStore(pool);
await store.migrate();

const client = new Client({
  // The server, its channels and roles. What people write is none of the bot's business.
  intents: [GatewayIntentBits.Guilds],
  allowedMentions: { parse: [] },
  makeCache: Options.cacheWithLimits({ MessageManager: 0 }),
});
const connection = new Connection(Date.now);
let health: Server | undefined;

const desk = new Desk(client, config.guildId, store);
const docs = new Docs(config.docsTexts);
const tickets = new Tickets(store, desk, now, report);
const changelog = new Changelog(store, desk, findReleases);
const bot = new Bot(
  config.guildId,
  desk,
  tickets,
  new Contributors(
    agreementText(
      readFileSync(new URL("../agreement.md", import.meta.url), "utf8"),
    ),
    store,
    desk,
    findGithubUser,
    now,
    report,
  ),
  docs,
  store,
);

client.on(Events.InteractionCreate, (interaction) => bot.handle(interaction));
client.on(Events.Error, (error) => log.error("Discord reports", error));
client.on(Events.ShardReady, () => connection.stands());
client.on(Events.ShardResume, () => connection.stands());
client.on(Events.ShardReconnecting, () => connection.broke());
client.on(Events.ShardDisconnect, () => connection.broke());
client.once(Events.ClientReady, async (ready) => {
  try {
    await ready.application.commands.set(
      commands.map((command) => command.toJSON()),
      config.guildId,
    );
    // Not earlier: a pod counts as started from then on, which a wrong token must not look like.
    health = serveHealth(config.healthPort, connection);
    log.info("ready", { as: ready.user.tag });
  } catch (error) {
    // Without its commands nobody can use the bot, as when it was never let into the server.
    log.error("the commands were not taken", error);
    process.exit(1);
  }
});

const stopping = new AbortController();
for (const signal of ["SIGTERM", "SIGINT"] as const)
  process.once(signal, async () => {
    stopping.abort();
    // Discord may be out of reach, and then never answers the goodbye.
    setTimeout(() => process.exit(), longestGoodbye).unref();
    health?.close();
    await bot.idle();
    await client.destroy();
    await pool.end();
  });

await client.login(config.token);

/** Does its work now and then again and again until the bot stops, sooner after a failure. */
async function keepDoing(
  what: string,
  interval: number,
  work: () => Promise<void>,
) {
  while (!stopping.signal.aborted) {
    let next = interval;
    try {
      await work();
    } catch (error) {
      log.error(`${what} failed`, error);
      next = minute;
    }
    await pause(next, undefined, { signal: stopping.signal }).catch(() => {});
  }
}

await Promise.all([
  keepDoing("reading the docs", hour, () => docs.refresh()),
  // Well within the 60 questions an hour that GitHub answers.
  keepDoing("looking for new releases", 5 * minute, () => changelog.catchUp()),
  keepDoing("looking after the tickets", 5 * minute, async () => {
    await tickets.makeUp();
    await store.forgetClosedBefore(new Date(Date.now() - keepClosedTickets));
  }),
]);
