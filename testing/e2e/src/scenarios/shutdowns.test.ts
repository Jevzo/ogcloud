import assert from "node:assert/strict";
import { test } from "node:test";
import {
  serverKill,
  serverList,
  serverRequest,
  serverStop,
} from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import { join, type Player } from "../bots.ts";
import { GROUPS } from "../seed.ts";
import {
  moveTo,
  onlinePlayer,
  playerName,
  playersOf,
  runningServer,
  SERVER_START_MS,
  scenario,
} from "../suite.ts";
import { eventually } from "../wait.ts";

// A server that goes away takes nobody off the network: its players go on to a lobby on the same connection. A stop
// drains the server first, which moves them when the group's drain timeout is over; a kill just breaks off.
const MOVED_ON_MS = 180_000;
const { context } = scenario();

const ENDINGS = [
  { name: "stopped", end: serverStop },
  { name: "killed", end: serverKill },
] as const;

// Each kind ends a player's connection in its own way: 1.8 without a word, Fabric with vanilla's reason.
for (const group of [GROUPS.legacy, GROUPS.fabric]) {
  for (const { name, end } of ENDINGS) {
    test(`a player on a ${group} server that is ${name} goes on to the lobby`, async (t) => {
      const player = await join(context.target, playerName("stay"));
      playersOf(t).push(player);
      await moveTo(context.api, player.name, group);
      const server = await serverOf(player);

      await assertGoesOnFrom(server, player, end);
      // The group's next server, which the scenarios after this one need.
      await runningServer(context.api, group);
    });
  }
}

test("players on a lobby that is stopped, then killed, go on to the other one", async (t) => {
  const players = playersOf(t);
  // Two, so that the autoscaler does not take the spare lobby away again (seed.ts).
  for (let index = 0; index < 2; index++) {
    players.push(await join(context.target, playerName("lobby")));
  }
  for (const { end } of ENDINGS) {
    const [player] = players;
    assert.ok(player);
    const server = await serverOf(player);
    await anotherLobby(server);

    await assertGoesOnFrom(server, player, end);
  }
  players.forEach(assertConnected);
});

/** Ends the server and follows the player from it to a lobby. */
async function assertGoesOnFrom(
  server: string,
  player: Player,
  end: (typeof ENDINGS)[number]["end"],
): Promise<void> {
  expectStatus(await end(server, context.api), 202, `Ending ${server}`);
  const next = await movedOn(player, server);
  assert.ok((await lobbies()).includes(next), `${next} is no lobby`);
}

/** The server the player is on now. */
function serverOf(player: Player): Promise<string> {
  return eventually(
    `${player.name} to be on a server`,
    async () =>
      (await onlinePlayer(context.api, player.name))?.session.serverId ??
      undefined,
  );
}

/** The server the player reached after [left], still on their first connection. */
async function movedOn(player: Player, left: string): Promise<string> {
  const next = await eventually(
    `${player.name} to go on from ${left}`,
    async () => {
      assertConnected(player);
      const current = await serverOf(player);
      return current === left ? undefined : current;
    },
    MOVED_ON_MS,
  );
  assertConnected(player);
  return next;
}

function assertConnected(player: Player): void {
  assert.equal(player.kicked(), undefined);
  assert.doesNotMatch(player.progress(), /^(ended|error)/);
}

async function lobbies(): Promise<string[]> {
  return expectStatus(
    await serverList({ groupId: GROUPS.lobby, state: "RUNNING" }, context.api),
    200,
    "Listing the lobby's servers",
  ).map(({ id }) => id);
}

/** Makes sure that a lobby besides [server] runs. */
async function anotherLobby(server: string): Promise<void> {
  const another = async () =>
    (await lobbies()).find((id) => id !== server) ?? undefined;
  if ((await another()) !== undefined) {
    return;
  }
  expectStatus(
    await serverRequest({ groupId: GROUPS.lobby }, context.api),
    202,
    "Requesting another lobby",
  );
  await eventually("another lobby to run", another, SERVER_START_MS);
}
