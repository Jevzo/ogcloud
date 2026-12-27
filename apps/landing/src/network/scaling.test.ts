import assert from "node:assert/strict";
import { test } from "node:test";
import { decide, type ServerLoad } from "./scaling.ts";

// The example of the docs' page on groups.
const scaling = {
  fewest: 2,
  most: 20,
  playersPerServer: 50,
  startAbove: 0.8,
  stopBelow: 0.3,
};
const running = (...players: number[]): ServerLoad[] =>
  players.map((count, id) => ({
    id,
    state: "running",
    players: count,
    since: id,
  }));

test("starts what is missing to the fewest servers", () => {
  assert.deepEqual(decide(scaling, []), {
    start: 2,
    reason: "fewest",
    stop: [],
  });
  assert.equal(decide(scaling, running(0)).start, 1);
  assert.equal(decide(scaling, running(0, 0)).start, 0);
});

test("starts one more above the threshold, and counts one on its way as room", () => {
  assert.equal(decide(scaling, running(40, 40)).start, 0);
  assert.equal(decide(scaling, running(41, 40)).start, 1);
  const onItsWay: ServerLoad = {
    id: 9,
    state: "starting",
    players: 0,
    since: 9,
  };
  assert.equal(decide(scaling, [...running(41, 40), onItsWay]).start, 0);
});

test("never starts more than the most", () => {
  const full = { ...scaling, most: 2 };
  assert.equal(decide(full, running(50, 50)).start, 0);
});

test("a crashed server neither holds players nor takes a place", () => {
  const crashed: ServerLoad = { id: 9, state: "crashed", players: 0, since: 9 };
  assert.equal(
    decide({ ...scaling, most: 2 }, [...running(0), crashed]).start,
    1,
  );
});

test("stops empty servers, the youngest first, and keeps the rest from filling up", () => {
  assert.deepEqual(decide(scaling, running(60, 0, 0, 0, 0)).stop, [4, 3]);
  assert.deepEqual(decide(scaling, running(0, 0, 0, 0)).stop, [3, 2]);
  assert.deepEqual(decide(scaling, running(10, 10, 10)).stop, []);
});
