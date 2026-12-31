import assert from "node:assert/strict";
import { test } from "node:test";
import { tellingPart, words } from "./words.ts";

test("forms of a word are one", () => {
  for (const forms of [
    ["crash", "crashes", "crashed", "crashing"],
    ["server", "servers", "Servers"],
    ["update", "updating", "upgrade", "upgrades"],
    ["ImagePullBackOff"],
  ])
    assert.equal(
      new Set(forms.map((form) => words(form).join(" "))).size,
      1,
      forms.join(", "),
    );
  assert.deepEqual(words("ImagePullBackOff"), words("image pull back off"));
});

test("of a log stays what tells the problem, worst first and each once", () => {
  const line = "ERROR could not connect to 10.0.0.1:5432";
  const log = [
    "[12:00:01 INFO]: Done (3.2s)!",
    "[12:00:02 WARN]: Can not keep up, lost 20 ticks",
    `[12:00:03] ${line}`,
    `[12:00:04] ${line}`,
    "\tat com.example.Main(Main.java:3)",
  ].join("\n");
  assert.equal(
    tellingPart(log),
    "ERROR could not connect to\nWARN]: Can not keep up, lost 20 ticks",
  );
});

test("a huge line of one kind keeps nobody waiting", () => {
  const started = performance.now();
  tellingPart(`error ${"a.".repeat(500_000)}\n${"0f".repeat(200_000)}`);
  assert.ok(performance.now() - started < 1000);
});
