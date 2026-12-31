import assert from "node:assert/strict";
import { test } from "node:test";
import { DocsIndex, type DocsPage } from "./search.ts";

const row = (first: string, second: string) =>
  `| What you see | Why, and what to do |\n| --- | --- |\n| ${first} | ${second} |`;

const pages: DocsPage[] = [
  {
    url: "/run/troubleshooting",
    title: "When something is wrong",
    headings: [
      { id: "servers", content: "Servers" },
      { id: "players", content: "Players" },
    ],
    contents: [
      {
        heading: "servers",
        table: "t0",
        content: row(
          'A server stays on "Requested"',
          'The limit is reached. The log says "Kubernetes refuses servers of group" and why',
        ),
      },
      {
        heading: "servers",
        table: "t0",
        content: row("A server crashes when it starts", "Look at its memory"),
      },
      {
        heading: "players",
        table: "t1",
        content: row('"No servers are available"', "Look at the default group"),
      },
    ],
  },
  {
    url: "/run/upgrades",
    title: "Upgrades",
    description: "Move to a newer release",
    headings: [{ id: "before", content: "Before" }],
    contents: [
      { content: "Go one release at a time." },
      { heading: "before", content: "Back up the database\nfirst." },
    ],
  },
  {
    url: "/api/groups",
    title: "Groups",
    headings: [{ id: "restart", content: "Restart a group" }],
    contents: [
      { heading: "restart", content: "POST /api/v1/groups/{id}/restart" },
    ],
  },
];
const index = new DocsIndex(pages);
const paths = (question: string) =>
  index.search(question).map(({ path }) => path);

test("a question finds its section, whatever form its words have", () => {
  assert.equal(
    paths("my server is crashing")[0],
    "/run/troubleshooting/#servers",
  );
  assert.equal(paths("How do I update OgCloud?")[0], "/run/upgrades");
});

test("a message that stands in the docs word by word comes first", () => {
  const [hit] = index.search("No servers are available. Please try again.");
  assert.deepEqual(hit, {
    path: "/run/troubleshooting/#players",
    page: "When something is wrong",
    heading: "Players",
    snippets: ['**"No servers are available"**: Look at the default group'],
  });
});

test("a pasted log is looked up by the line that tells what is wrong", () => {
  const log = [
    "2026-12-31T10:00:00.123Z INFO starting on 10.42.0.17:9090",
    '2026-12-31T10:00:01.456Z WARN Kubernetes refuses servers of group lobby; trying again: pods "lobby-01a2c97e39b1" is forbidden',
    "\tat io.fabric8.kubernetes.client.Foo(Foo.java:12)",
  ].join("\n");
  assert.equal(paths(log)[0], "/run/troubleshooting/#servers");
});

test("what the docs say nothing about finds nothing", () => {
  assert.deepEqual(paths("what is the meaning of life"), []);
  assert.deepEqual(paths("the and of"), []);
  assert.deepEqual(new DocsIndex([]).search("anything"), []);
});

test("the API's pages come first only for whoever names it", () => {
  assert.equal(
    paths("restart a group with the api")[0],
    "/api/groups/#restart",
  );
});
