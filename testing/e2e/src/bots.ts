import { type Bot, createBot } from "mineflayer";
import { configurationPackets } from "./protocol.ts";
import type { Target } from "./target.ts";
import { eventually } from "./wait.ts";

/**
 * The versions bots join with, all through the Via plugins on the proxy (D-0079): the newest mineflayer speaks, a
 * steady one for scenarios that stay online (mineflayer's 1.21.2+ bots are kicked for invalid_player_movement within
 * seconds, even standing still), and 1.8.
 */
export const CURRENT_VERSION = "26.1";
export const STEADY_VERSION = "1.20.4";
export const LEGACY_VERSION = "1.8.8";

/** A bot and what happened to it: chat in arrival order, why it was disconnected, and how far it got. */
export interface Player {
  readonly name: string;
  readonly bot: Bot;
  readonly messages: readonly string[];
  readonly kicked: () => string | undefined;
  /** The connection's last step, such as "logged in" or "ended: socketClosed", for failures to report. */
  readonly progress: () => string;
}

const SPAWN_TIMEOUT_MS = 90_000;
const CONFIGURATION = "configuration";

/** Joins through the load balancer in offline mode (D-0162) and resolves once the bot stands on a backend. */
export async function join(
  target: Target,
  name: string,
  version = STEADY_VERSION,
): Promise<Player> {
  const player = connect(target, name, version);
  await new Promise<void>((resolve, reject) => {
    // A bot that never spawned would otherwise stay connected and hold a slot on the network.
    const timer = setTimeout(() => {
      player.bot.quit();
      reject(new Error(`${name} did not spawn within ${SPAWN_TIMEOUT_MS} ms`));
    }, SPAWN_TIMEOUT_MS);
    const fail = (reason: string) => {
      clearTimeout(timer);
      reject(new Error(`${name} could not join: ${reason}`));
    };
    player.bot.once("spawn", () => {
      clearTimeout(timer);
      resolve();
    });
    player.bot.once("kicked", (reason) => fail(`kicked: ${text(reason)}`));
    player.bot.once("end", (reason) => fail(`the connection ended: ${reason}`));
    player.bot.once("error", (error: NodeJS.ErrnoException) =>
      fail(error.message || error.code || "connection error"),
    );
  });
  return player;
}

function connect(target: Target, name: string, version: string): Player {
  const bot = createBot({
    host: target.minecraftHost,
    port: target.minecraftPort,
    username: name,
    version,
    auth: "offline",
    hideErrors: true,
    // Bots stand still: simulated movement translated across versions gets kicked as invalid_player_movement.
    physicsEnabled: false,
    // Few chunks per bot, so hundreds fit one process in a load run (T-0609).
    viewDistance: "tiny",
  });
  dropPlayPacketsWhileConfiguring(bot);
  dropReportsFromTheAir(bot);
  const messages: string[] = [];
  let kickReason: string | undefined;
  let progress = "connecting";
  bot.on("messagestr", (message) => {
    messages.push(message);
  });
  bot.on("kicked", (reason) => {
    kickReason = text(reason);
  });
  bot.on("login", () => {
    progress = "logged in";
  });
  bot.on("spawn", () => {
    progress = "spawned";
  });
  bot.on("end", (reason) => {
    progress = `ended: ${reason}`;
  });
  bot.on("error", (error: NodeJS.ErrnoException) => {
    progress = `error: ${error.message || error.code}`;
  });
  return {
    name,
    bot,
    messages,
    kicked: () => kickReason,
    progress: () => progress,
  };
}

/**
 * mineflayer keeps writing play packets for a moment after a server switch has put the client back into the
 * configuration state (PrismarineJS/mineflayer#3292); they go out unmapped and Velocity disconnects the bot. A vanilla
 * client sends only configuration packets there, so the bot drops the rest.
 */
function dropPlayPacketsWhileConfiguring(bot: Bot): void {
  const client = bot._client;
  const write = client.write.bind(client);
  let allowed: ReadonlySet<string> | undefined;
  client.write = (name, params) => {
    if (String(client.state) === CONFIGURATION) {
      allowed ??= configurationPackets(
        (bot.registry as { protocol?: unknown }).protocol,
      );
      if (allowed.size > 0 && !allowed.has(name)) {
        return;
      }
    }
    write(name, params);
  };
}

/**
 * Bots do not fall, so one whose ground goes, as leaves do, stands in the air and is kicked for flying after 4 s. A
 * server judges by what the client reports, so a bot that has not moved reports no place in the air.
 */
function dropReportsFromTheAir(bot: Bot): void {
  const client = bot._client;
  const write = client.write.bind(client);
  let reported = "";
  client.write = (name, params) => {
    if (name === "position" || name === "position_look") {
      const { x, y, z } = params as { x: number; y: number; z: number };
      const place = `${x} ${y} ${z}`;
      const moved = place !== reported;
      reported = place;
      const below = bot.entity.position.offset(0, -0.5, 0);
      if (
        name === "position" &&
        !moved &&
        bot.blockAt(below)?.boundingBox === "empty"
      ) {
        return;
      }
    }
    write(name, params);
  };
}

/** The first chat message matching [pattern], once it arrives. */
export function message(
  player: Player,
  pattern: RegExp,
  timeoutMs?: number,
): Promise<RegExpMatchArray> {
  return eventually(
    `${player.name} to read ${pattern}`,
    () =>
      player.messages
        .map((text) => text.match(pattern))
        .find((match) => match !== null) ?? undefined,
    timeoutMs,
  );
}

/** The chat components [player] receives from now on, as JSON. */
export function recordComponents(player: Player): readonly string[] {
  const components: string[] = [];
  player.bot.on("message", (message) => {
    components.push(JSON.stringify(message.json));
  });
  // Since 1.19 a server's chat renderer travels as a player chat's unsigned content, which clients show instead of
  // the plain message; mineflayer reports only the plain one.
  player.bot._client.on(
    "player_chat",
    (packet: { unsignedChatContent?: unknown }) => {
      if (packet.unsignedChatContent !== undefined) {
        components.push(JSON.stringify(packet.unsignedChatContent));
      }
    },
  );
  return components;
}

/** Joins until the network turns the player away with [reason]: a changed setting takes a moment to reach it. */
export async function expectRefusal(
  target: Target,
  name: string,
  reason: string,
): Promise<void> {
  await eventually(`${name} to be turned away with "${reason}"`, async () => {
    let player: Player;
    try {
      player = await join(target, name);
    } catch (error) {
      if (error instanceof Error && error.message.includes(reason)) {
        return true;
      }
      throw error;
    }
    leave(player);
    throw new Error(`${name} got in`);
  });
}

export function leave(...players: readonly Player[]): void {
  for (const player of players) {
    player.bot.quit();
  }
}

// mineflayer hands over kick reasons as text or as chat components.
function text(reason: unknown): string {
  return typeof reason === "string" ? reason : JSON.stringify(reason);
}
