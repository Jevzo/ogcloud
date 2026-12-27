import assert from "node:assert/strict";
import { test } from "node:test";
import {
  BEAT,
  CRASH_NEWS_TIME,
  crash,
  type GroupId,
  type Network,
  openNetwork,
  playersOn,
  type Server,
  step,
} from "./network.ts";
import { seeded } from "./random.ts";
import { CROWD, NARROW, OPENING, WIDE } from "./rules.ts";

const opened = (random = seeded(1), rules = WIDE) =>
  openNetwork(OPENING.players, OPENING.servers, rules, random);

function run(
  network: Network,
  seconds: number,
  { rules = WIDE, random = seeded(2) } = {},
): Network {
  let now = network;
  for (let beat = 0; beat < seconds * 4; beat++) now = step(now, rules, random);
  return now;
}

const serversOf = (network: Network, group: GroupId): Server[] =>
  network.servers.filter((server) => server.group === group);
const first = (network: Network, group: GroupId): Server => {
  const server = serversOf(network, group).find(
    ({ state }) => state === "running",
  );
  assert.ok(server);
  return server;
};

test("opens with everybody on a server and nothing left to do", () => {
  const network = opened();
  assert.equal(network.players.length, OPENING.players);
  assert.equal(network.servers.length, 4);
  const later = run(network, 10);
  assert.equal(later.servers.length, 4);
  assert.equal(later.news, null);
});

test("grows with its players and shrinks again to the fewest servers", () => {
  const evening = run({ ...opened(), wanted: CROWD.wide.evening }, 40);
  assert.equal(evening.players.length, CROWD.wide.evening);
  assert.equal(serversOf(evening, "lobby").length, 3);
  assert.equal(serversOf(evening, "bedwars").length, 3);

  const night = run({ ...evening, wanted: 0 }, 60);
  assert.equal(night.players.length, 0);
  assert.equal(serversOf(night, "lobby").length, 2);
  assert.equal(serversOf(night, "bedwars").length, 1);
  assert.equal(serversOf(night, "survival").length, 1);
});

test("nobody is lost when a server crashes, and a new one takes its place", () => {
  const evening = run({ ...opened(), wanted: CROWD.wide.evening }, 40);
  for (const group of ["lobby", "bedwars", "survival"] as const) {
    const server = first(evening, group);
    const on = playersOn(evening, server.id);
    const after = crash(evening, WIDE, seeded(3), server.id);
    assert.deepEqual(after.news, {
      kind: "crashed",
      group,
      moved: on,
      lost: 0,
    });
    assert.equal(after.players.length, evening.players.length);
    assert.equal(playersOn(after, server.id), 0);
    const later = run(after, 20);
    assert.equal(
      serversOf(later, group).length,
      serversOf(evening, group).length,
    );
    assert.ok(!later.servers.some(({ id }) => id === server.id));
  }
});

test("without a lobby players lose the connection and come back", () => {
  const random = seeded(4);
  let network = opened();
  for (const { id } of serversOf(network, "lobby"))
    network = crash(network, WIDE, random, id);
  assert.equal(network.news?.kind === "crashed" && network.news.lost > 0, true);
  assert.ok(network.players.length < OPENING.players);
  assert.equal(run(network, 20).players.length, OPENING.players);
});

test("TestoThorsten stays while anybody does", () => {
  const few = run({ ...opened(), wanted: 1 }, 30);
  assert.deepEqual(
    few.players.map(({ isThorsten }) => isThorsten),
    [true],
  );
});

test("whatever visitors do, places and slots are taken once and no group outgrows its limit", () => {
  for (const [rules, most] of [
    [WIDE, CROWD.wide.most],
    [NARROW, CROWD.narrow.most],
  ] as const) {
    const random = seeded(5);
    let network = opened(random, rules);
    for (let beat = 0; beat < 3_000; beat++) {
      if (random() < 0.02)
        network = { ...network, wanted: Math.floor(random() * (most + 1)) };
      if (random() < 0.03) {
        const server =
          network.servers[Math.floor(random() * network.servers.length)];
        if (server) network = crash(network, rules, random, server.id);
      }
      network = step(network, rules, random);
      const places = network.players.map(
        ({ place }) => `${place.slot}/${place.tile}`,
      );
      assert.equal(new Set(places).size, places.length);
      const slots = network.servers.map(({ slot }) => slot);
      assert.equal(new Set(slots).size, slots.length);
      for (const group of ["lobby", "bedwars", "survival"] as const)
        assert.ok(
          serversOf(network, group).filter(({ state }) => state !== "crashed")
            .length <= rules.scaling[group].most,
        );
      const alive = new Set(
        network.servers
          .filter(({ state }) => state === "running")
          .map(({ id }) => id),
      );
      assert.ok(network.players.every(({ server }) => alive.has(server)));
    }
    assert.equal(
      run({ ...network, wanted: most }, 60, { rules }).players.length,
      most,
    );
  }
});

test("a phone's network never uses the slots a phone does not show, crashes included", () => {
  const random = seeded(6);
  let network = opened(random, NARROW);
  for (let crashes = 0; crashes < 40; crashes++) {
    network = run({ ...network, wanted: CROWD.narrow.most }, 3, {
      rules: NARROW,
      random,
    });
    for (const { slot } of network.servers) assert.ok(slot !== 3 && slot !== 7);
    const running = network.servers.filter(({ state }) => state === "running");
    const server = running[Math.floor(random() * running.length)];
    if (server) network = crash(network, NARROW, random, server.id);
  }
});

test("the news of a crash stands long enough to be read, and a second crash replaces it", () => {
  const random = seeded(2);
  const evening = run({ ...opened(), wanted: CROWD.wide.evening }, 40);
  const crashed = crash(evening, WIDE, random, first(evening, "bedwars").id);
  let network = crashed;
  for (let time = 0; time < CRASH_NEWS_TIME; time += BEAT) {
    assert.equal(network.news, crashed.news);
    network = step(network, WIDE, random);
  }
  const again = crash(network, WIDE, random, first(network, "lobby").id);
  assert.ok(again.news?.kind === "crashed" && again.news.group === "lobby");
});

test("the same seed gives the same network", () => {
  assert.deepEqual(opened(seeded(9)), opened(seeded(9)));
});
