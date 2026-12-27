import assert from "node:assert/strict";
import { test } from "node:test";
import { evening } from "./evening.ts";

test("the evening starts and ends with the fewest servers and peaks in between", () => {
  const moments = evening();
  const total = moments.map(
    ({ servers }) => servers.lobby + servers.bedwars + servers.survival,
  );
  assert.equal(moments.at(-1)?.minute, 540);
  assert.equal(total[0], 5);
  assert.equal(total.at(-1), total[0]);
  assert.equal(Math.max(...total), 15);
});
