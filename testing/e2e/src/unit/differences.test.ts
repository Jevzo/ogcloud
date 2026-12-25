import assert from "node:assert/strict";
import { test } from "node:test";
import { differences } from "../differences.ts";

test("equal views have none, whatever the order of their lists and the fields one release lacks", () => {
  const before = [
    { id: "lobby", settings: { players: 50, tags: ["a", "b"] }, version: 1 },
    { id: "proxy", settings: { players: 500, tags: [] }, gone: true },
  ];
  const after = [
    { id: "proxy", settings: { players: 500, tags: [], added: 1 } },
    { id: "lobby", settings: { players: 50, tags: ["a", "b"] }, version: 7 },
  ];

  assert.deepEqual(differences(before, after, "groups"), []);
});

test("a changed value, a lost one and a list that lost or gained an entry are each named", () => {
  assert.deepEqual(
    differences(
      [{ id: "lobby", kept: "x", text: "Hi" }, { id: "smp" }],
      [{ id: "lobby", kept: "x", text: null }, { id: "new" }],
      "groups",
    ),
    [
      'groups[lobby].text was "Hi", now null',
      "groups[smp] is gone",
      "groups[new] is new",
    ],
  );
  assert.deepEqual(differences(["a", "b"], ["a"], "nodes"), [
    "nodes[1] is gone",
  ]);
});
