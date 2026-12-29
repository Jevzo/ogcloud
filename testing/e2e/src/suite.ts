import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { after, before, type TestContext } from "node:test";
import {
  type Call,
  commandRun,
  type JobView,
  jobList,
  type NetworkSettingsFields,
  networkGet,
  networkUpdate,
  type OnlinePlayerView,
  type PermissionGroupSettings,
  permissionGroupCreate,
  permissionGroupDelete,
  playerOnline,
  playerTransfer,
  rankSet,
  serverGet,
  serverList,
} from "@ogcloud/api-client";
import { asClient, expectStatus } from "./api.ts";
import {
  join,
  LEGACY_VERSION,
  leave,
  type Player,
  STEADY_VERSION,
} from "./bots.ts";
import { trustInternalCa } from "./cluster.ts";
import { GROUPS } from "./seed.ts";
import { loadState, type SeedState } from "./state.ts";
import { type Target, targetFromEnv } from "./target.ts";
import { eventually } from "./wait.ts";

/** How long a server may take to start on a busy test node. */
export const SERVER_START_MS = 300_000;

/** What every scenario starts from: the target, the seed's logins, and the API as the suite's machine client. */
export interface Suite {
  readonly target: Target;
  readonly state: SeedState;
  readonly api: Call;
}

export async function suite(): Promise<Suite> {
  const target = targetFromEnv();
  await trustInternalCa(target);
  const state = await loadState(target);
  if (state?.client === undefined) {
    throw new Error(
      `${target.stateDir} holds no seed; run mise run seed first`,
    );
  }
  return { target, state, api: asClient(target, state.client) };
}

/**
 * Sets up one scenario file: the suite is ready before its tests, and every bot in [players] leaves after them.
 * [context] reads the suite once the tests run.
 */
export function scenario(): {
  readonly context: Suite;
  readonly players: Player[];
} {
  let ready: Suite | undefined;
  const players: Player[] = [];
  before(async () => {
    ready = await suite();
  });
  after(() => leave(...players));
  const current = (): Suite => {
    if (ready === undefined) {
      throw new Error("The scenario's suite is read before its tests run");
    }
    return ready;
  };
  return {
    context: {
      get target() {
        return current().target;
      },
      get state() {
        return current().state;
      },
      get api() {
        return current().api;
      },
    },
    players,
  };
}

/**
 * The bots of one test, which leave when it ends. The seeded lobby holds four players a server: bots that stayed until
 * the file ended filled it, and a move into a full lobby leaves its player in place (D-0176).
 */
export function playersOf(t: TestContext): Player[] {
  const players: Player[] = [];
  t.after(() => leave(...players));
  return players;
}

/** A fresh, valid Minecraft name, so scenarios never share a player. */
export function playerName(prefix: string): string {
  return `${prefix}${randomBytes(3).toString("hex")}`.slice(0, 16);
}

/** The named player, while the API lists them online. */
export async function onlinePlayer(
  api: Call,
  name: string,
): Promise<OnlinePlayerView | undefined> {
  const online = expectStatus(
    await playerOnline({}, api),
    200,
    "Listing the online players",
  );
  return online.items.find((player) => player.name === name);
}

/** Gives the named player a rank of their own, which goes when the test ends; returns their uuid. */
export async function giveRank(
  t: TestContext,
  api: Call,
  name: string,
  rank: { readonly id: string } & Partial<
    Pick<PermissionGroupSettings, "display" | "permissions">
  >,
): Promise<string> {
  const { id, ...looks } = rank;
  expectStatus(
    await permissionGroupCreate(
      {
        id,
        settings: {
          name: id,
          weight: 5,
          defaultGroup: false,
          display: {
            chatPrefix: "",
            chatSuffix: "",
            nameFormat: "{name}",
            tabPrefix: "",
          },
          permissions: {},
          ...looks,
        },
      },
      api,
    ),
    201,
    `Creating the rank ${id}`,
  );
  t.after(async () =>
    expectStatus(
      await permissionGroupDelete(id, api),
      204,
      `Deleting the rank ${id}`,
    ),
  );
  const { uuid } = await eventually(`${name} to be online`, () =>
    onlinePlayer(api, name),
  );
  expectStatus(
    await rankSet(uuid, { permissionGroupId: id, duration: "-1" }, api),
    200,
    `Giving ${name} the rank ${id}`,
  );
  return uuid;
}

/** The group of the backend the named player is on, once the API reports one. */
export async function groupOf(
  api: Call,
  name: string,
): Promise<string | undefined> {
  const serverId = (await onlinePlayer(api, name))?.session.serverId;
  if (serverId === undefined || serverId === null) {
    return undefined;
  }
  return expectStatus(
    await serverGet(serverId, api),
    200,
    `Reading server ${serverId}`,
  ).groupId;
}

/** The id of a server of [groupId], once one runs. */
export async function runningServer(
  api: Call,
  groupId: string,
): Promise<string> {
  const { id } = await eventually(
    `a ${groupId} server to run`,
    async () =>
      expectStatus(
        await serverList({ groupId }, api),
        200,
        "Listing the servers",
      ).find(({ state }) => state === "RUNNING"),
    SERVER_START_MS,
  );
  return id;
}

/** Waits until [job] has ended and returns it, failing with its message unless it succeeded. */
export async function finishedJob(
  api: Call,
  job: JobView,
  timeoutMs?: number,
): Promise<JobView> {
  const ended = await eventually(
    `${job.kind} ${job.id} to end`,
    async () => {
      // Newest first, so the first page holds a job that has just started.
      const { items } = expectStatus(
        await jobList({}, api),
        200,
        "Listing the jobs",
      );
      return items.find(({ id, finishedAt }) => id === job.id && finishedAt);
    },
    timeoutMs,
  );
  assert.equal(ended.state, "SUCCEEDED", ended.message);
  return ended;
}

/**
 * Moves the named player to [groupId] through the API and waits until they are there. The group may have no server for
 * a while: on a full test node, one more lobby pushes a lower-priority server off, and nobody can move there meanwhile.
 */
export async function moveTo(
  api: Call,
  name: string,
  groupId: string,
): Promise<void> {
  const player = await eventually(`${name} to be online`, () =>
    onlinePlayer(api, name),
  );
  await runningServer(api, groupId);
  expectStatus(
    await playerTransfer(player.uuid, { groupId }, api),
    202,
    `Moving ${name} to ${groupId}`,
  );
  await arrival(api, name, groupId);
}

/** Waits until the named player is on a server of [groupId]. */
export async function arrival(
  api: Call,
  name: string,
  groupId: string,
): Promise<void> {
  await eventually(`${name} to reach ${groupId}`, async () =>
    (await groupOf(api, name)) === groupId ? groupId : undefined,
  );
}

/** Runs [command] on the console of the server the named player is on. */
export async function runBeside(
  api: Call,
  name: string,
  command: string,
): Promise<void> {
  const id = (await onlinePlayer(api, name))?.session.serverId ?? null;
  expectStatus(
    await commandRun({ target: "SERVER", id, command }, api),
    202,
    `Running ${command}`,
  );
}

/** Runs [body] with the network's settings changed by [change], [what], and puts them back afterwards. */
export async function withNetworkSettings<T>(
  api: Call,
  change: Partial<NetworkSettingsFields>,
  what: string,
  body: () => Promise<T>,
): Promise<T> {
  const current = expectStatus(
    await networkGet(api),
    200,
    "Reading the network",
  );
  const changed = expectStatus(
    await networkUpdate(
      {
        settings: { ...current.settings, ...change },
        version: current.version,
      },
      api,
    ),
    200,
    what,
  );
  const undo = async () =>
    expectStatus(
      await networkUpdate(
        { settings: current.settings, version: changed.version },
        api,
      ),
      200,
      `Undoing: ${what}`,
    );
  let result: T;
  try {
    result = await body();
  } catch (error) {
    // What the scenario itself says matters most; a failed undo only comes along.
    await undo().catch((undoing: unknown) => {
      throw new AggregateError(
        [error, undoing],
        `${error instanceof Error ? error.message : error}; and undoing "${what}" failed too`,
        { cause: error },
      );
    });
    throw error;
  }
  await undo();
  return result;
}

export interface Someone extends Player {
  readonly uuid: string;
}

/** A bot on [group], until [t] ends, and its uuid. */
export async function playerOn(
  t: TestContext,
  { target, api }: Suite,
  prefix: string,
  group: string = GROUPS.lobby,
): Promise<Someone> {
  const version = group === GROUPS.legacy ? LEGACY_VERSION : STEADY_VERSION;
  const player = await join(target, playerName(prefix), version);
  playersOf(t).push(player);
  if (group !== GROUPS.lobby) await moveTo(api, player.name, group);
  const { uuid } = await eventually(`${player.name} to be online`, () =>
    onlinePlayer(api, player.name),
  );
  return { ...player, uuid };
}

/** Brings [player] to the server [other] is on, as their group may have several, and after them when that server stops. */
export async function meet(
  api: Call,
  player: Someone,
  other: Player,
): Promise<void> {
  const serverOf = async ({ name }: Player) =>
    (await onlinePlayer(api, name))?.session.serverId ?? undefined;
  let asked: string | undefined;
  await eventually(`${player.name} to be beside ${other.name}`, async () => {
    const serverId = await serverOf(other);
    if (serverId === undefined) return undefined;
    if ((await serverOf(player)) === serverId) return true;
    if (serverId === asked) return undefined;
    expectStatus(
      await playerTransfer(player.uuid, { serverId }, api),
      202,
      `Moving ${player.name} to ${other.name}`,
    );
    asked = serverId;
    return undefined;
  });
}
