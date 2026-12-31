import assert from "node:assert/strict";
import { test } from "node:test";
import { Connection } from "./health.ts";

test("a connection that breaks has five minutes to come back", () => {
  let time = 0;
  const connection = new Connection(() => time);
  connection.stands();
  time = 1_000_000;
  assert.ok(connection.healthy);

  connection.broke();
  time += 299_000;
  connection.broke();
  assert.ok(connection.healthy);
  time += 2_000;
  assert.ok(!connection.healthy);

  connection.stands();
  assert.ok(connection.healthy);
});
