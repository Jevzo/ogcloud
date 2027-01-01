import assert from "node:assert/strict";
import { beforeEach, test } from "node:test";
import { Changelog, type Release, releaseNotes } from "./changelog.ts";

const release = (version: string, day: number): Release => ({
  id: day,
  version,
  address: `https://example.com/${version}`,
  notes: "",
  publishedAt: new Date(Date.UTC(2027, 0, day)),
});

let until: Date | undefined;
let out: Release[];
let posted: string[];
let chosen: boolean;
let failing: string | undefined;
let changelog: Changelog;

beforeEach(() => {
  until = undefined;
  out = [release("2.1.0", 2), release("2.0.0", 1)];
  posted = [];
  chosen = true;
  failing = undefined;
  changelog = new Changelog(
    {
      postedUntil: async () => until,
      setPostedUntil: async (time) => {
        until = time;
      },
    },
    {
      hasChangelog: async () => chosen,
      postRelease: async ({ version }) => {
        if (version === failing) throw new Error("Discord is away");
        posted.push(version);
      },
    },
    async () => out,
  );
});

test("what is out at the first look is no news, and what comes out later is posted once", async () => {
  await changelog.catchUp();
  assert.deepEqual(posted, []);

  out = [release("2.2.0", 4), release("2.1.1", 3), ...out];
  await changelog.catchUp();
  await changelog.catchUp();

  assert.deepEqual(posted, ["2.1.1", "2.2.0"]);
});

test("the very first release is news when there was none before", async () => {
  const first = out;
  out = [];
  await changelog.catchUp();
  out = first;
  await changelog.catchUp();

  assert.deepEqual(posted, ["2.0.0", "2.1.0"]);
});

test("a release that could not be posted is posted later, those before it not again", async () => {
  await changelog.catchUp();
  out = [release("2.2.0", 4), release("2.1.1", 3), ...out];
  failing = "2.2.0";

  await assert.rejects(changelog.catchUp(), /Discord is away/);
  failing = undefined;
  await changelog.catchUp();

  assert.deepEqual(posted, ["2.1.1", "2.2.0"]);
});

test("nothing happens until an admin chose a channel", async () => {
  chosen = false;
  await changelog.catchUp();
  assert.equal(until, undefined);
});

test("the notes lose their version, the commits and the empty lines", () => {
  const link = "https://github.com/Jevzo/ogcloud";
  const notes = [
    `## [2.1.0](${link}/compare/v2.0.0...v2.1.0) (2026-12-30)`,
    "",
    "",
    "### Features",
    "",
    `* every table scrolls ([#189](${link}/issues/189)) ([5c25459](${link}/commit/5c25459cb3f7))`,
    `* **web:** lists in boxes ([32f05ab](${link}/commit/32f05abd1e93))`,
    "",
    "",
    "### Bug Fixes",
    "",
    `* **ui:** a flat line ([5704616](${link}/commit/5704616e1d08))`,
  ].join("\r\n");

  assert.equal(
    releaseNotes(notes),
    [
      "### Features",
      `- every table scrolls ([#189](${link}/issues/189))`,
      "- **web:** lists in boxes",
      "",
      "### Bug Fixes",
      "- **ui:** a flat line",
    ].join("\n"),
  );
  assert.equal(
    releaseNotes("OgCloud 2 is here.\n\n## What it does\n\n- all"),
    "OgCloud 2 is here.\n\n## What it does\n- all",
  );
});
