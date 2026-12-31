import { readFileSync } from "node:fs";
import { setTimeout as pause } from "node:timers/promises";
import { Client, Events, GatewayIntentBits, Options } from "discord.js";
import { Pool } from "pg";
import { agreementText, Contributors } from "./agreement.ts";
import { readConfig } from "./config.ts";
import { Bot } from "./discord/bot.ts";
import { commands } from "./discord/commands.ts";
import { Desk } from "./discord/desk.ts";
import { Docs } from "./docs.ts";
import { findGithubUser } from "./github.ts";
import { Connection, serveHealth } from "./health.ts";
import { log } from "./log.ts";
import { PostgresStore } from "./store.ts";
import { Tickets } from "./tickets.ts";

const hour = 60 * 60_000;
const retry = 60_000;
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
const health = serveHealth(config.healthPort, connection);

const desk = new Desk(client, config.guildId, store);
const docs = new Docs(config.docsTexts);
const bot = new Bot(
  config.guildId,
  desk,
  new Tickets(store, store, desk, now, report),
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
    health.close();
    await client.destroy();
    await pool.end();
  });

await client.login(config.token);

while (!stopping.signal.aborted) {
  let next = hour;
  try {
    await docs.refresh();
  } catch (error) {
    log.error("the docs were not read", error);
    next = retry;
  }
  await store
    .forgetClosedBefore(new Date(Date.now() - keepClosedTickets))
    .catch((error) => log.error("old tickets were not forgotten", error));
  await pause(next, undefined, { signal: stopping.signal }).catch(() => {});
}
