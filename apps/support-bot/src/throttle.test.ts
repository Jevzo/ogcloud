import assert from "node:assert/strict";
import { test } from "node:test";
import { Throttle } from "./throttle.ts";

test("each person has their own number of tries in any hour", () => {
  let minutes = 0;
  const throttle = new Throttle(2, () => new Date(minutes * 60_000));
  assert.ok(throttle.allows("a"));
  minutes = 30;
  assert.ok(throttle.allows("a"));
  assert.ok(!throttle.allows("a"));
  assert.ok(throttle.allows("b"));

  minutes = 60;
  assert.ok(throttle.allows("a"));
  assert.ok(!throttle.allows("a"));
});
