import assert from "node:assert/strict";
import { test } from "node:test";
import { type Agreement, agreementText } from "../agreement.ts";
import type { Ticket, TicketForm } from "../tickets.ts";
import { commands } from "./commands.ts";
import { t } from "./texts.ts";
import {
  agreementForm,
  agreementOffer,
  agreementPost,
  answer,
  askForm,
  contributorsOf,
  panel,
  releasePost,
  teamPost,
  threadName,
  ticketForm,
  waitingTickets,
  welcome,
} from "./views.ts";

/** What Discord admits, by the name of the field in what it is sent. */
const limits: Record<string, number> = {
  content: 2000,
  title: 256,
  description: 4096,
  value: 1024,
  label: 80,
};

/** Checks everything that is sent as Discord does; the builders check the rest as they turn into JSON. */
function admitted(sent: unknown): string {
  const text = JSON.stringify(sent, (key, value) => {
    const limit = limits[key];
    if (limit !== undefined && typeof value === "string")
      assert.ok(value.length <= limit, `${key} has ${value.length} characters`);
    return value;
  });
  assert.ok(!text.includes("{{"), "a placeholder was not filled in");
  return text;
}

const author = "123456789012345678";
const role = "223456789012345678";
const ticket: Ticket = {
  id: 1234,
  authorId: author,
  subject: "s".repeat(80),
  threadId: "1",
  teamPost: undefined,
  takenBy: undefined,
  openedAt: new Date(0),
  closed: false,
};
const form: TicketForm = {
  authorId: author,
  subject: ticket.subject,
  release: "r".repeat(40),
  text: "[all fine](https://example.com) ".repeat(125),
};
const text = agreementText(`Version 1\n${"x".repeat(4000)}`);
const agreement: Agreement = {
  id: 1,
  discordId: author,
  discordName: "rita_",
  realName: "Rita Example",
  githubId: 7,
  githubName: "rita",
  version: 1,
  textSha256: text.sha256,
  acceptedAt: new Date(0),
  messageId: undefined,
};

test("Discord takes every command and every form", () => {
  for (const command of commands) admitted(command);
  for (const view of [
    ticketForm(),
    agreementForm("0123456789ab"),
    askForm(),
    panel(),
  ])
    admitted(view);
});

test("the longest ticket fits, and one without its text as well", () => {
  assert.ok(threadName(ticket).length <= 100);
  admitted(welcome(ticket, form));
  admitted(teamPost(ticket, { ...form, text: "", release: "" }, role));
  admitted(teamPost(ticket, form, role));
});

test("no link hides where it leads", () => {
  for (const text of [
    "[a](http://x) and [https://discord.com/login](https://evil.example)",
    "\\[https://discord.com/login](https://evil.example)",
    "[https://discord.com\n/login](https://evil.example)",
  ]) {
    const [shown] = teamPost(ticket, { ...form, text }, role).embeds;
    assert.ok(shown?.data.description);
    assert.ok(!shown.data.description.includes("]("), text);
  }
});

test("only those on duty are mentioned, whatever a ticket says", () => {
  const post = teamPost(ticket, { ...form, text: "@everyone" }, role);
  assert.deepEqual(post.allowedMentions, { roles: [role] });
  assert.equal(post.content, `<@&${role}>`);
});

test("the tickets that wait fit, with a way to each that the team was told of", () => {
  const teamPost = { channelId: author, messageId: author };
  const many = Array(30).fill({ ...ticket, teamPost });
  const shown = waitingTickets(many, author);
  admitted({ content: `${"x".repeat(100)}\n${shown}` });
  assert.match(shown, /and 20 more$/);
  assert.ok(shown.includes(`/channels/${author}/${author}/${author}`));
  assert.match(waitingTickets([ticket], author), /- #1234 s+…?$/);
  assert.equal(waitingTickets([], author), "No ticket waits.");
});

test("a release is posted with its notes, as many whole lines as fit", () => {
  const release = {
    id: 1,
    version: "2.1.1",
    address: "https://example.com/v2.1.1",
    notes: "### Features\n\n* it works",
    publishedAt: new Date(0),
  };
  const [shown] = releasePost(release).embeds;
  assert.equal(shown?.data.title, "OgCloud 2.1.1 is out");
  assert.equal(shown?.data.description, "### Features\n- it works");
  admitted(releasePost({ ...release, notes: "" }));

  const line = `- ${"x".repeat(98)}`;
  const notes = Array(100).fill(line).join("\n");
  const [cut] = releasePost({ ...release, notes }).embeds;
  assert.ok(cut?.data.description?.endsWith(`${line}\n…`));
  admitted(releasePost({ ...release, notes }));
  admitted(releasePost({ ...release, notes: "x".repeat(9000) }));
});

test("who is on duty is told in words", () => {
  const about = { role: "@Support" };
  assert.match(t("duty.who", { ...about, count: 0 }), /^Nobody is/);
  assert.match(t("duty.who", { ...about, count: 1 }), /^1 person is/);
  assert.match(t("duty.who", { ...about, count: 2 }), /^2 people are/);
});

test("an agreement is offered, posted and looked up", () => {
  admitted(agreementOffer(text, undefined));
  admitted(agreementOffer(text, agreement));
  admitted(agreementPost(agreement));
  assert.match(contributorsOf([agreement]), /#1.*Rita Example/);
});

test("an answer from the docs fits, however long its sections are", () => {
  const hit = {
    path: "/run/upgrades/#before",
    page: "Upgrades",
    heading: "Before",
    snippets: ["s".repeat(5000), "s".repeat(5000)],
  };
  const addressOf = (path: string) => `https://docs.example.com${path}`;
  const shown = admitted(answer([hit, hit, hit], addressOf));
  assert.ok(shown.includes("https://docs.example.com/run/upgrades/#before"));
  assert.match(admitted(answer([], addressOf)), /Open a ticket/);
});
