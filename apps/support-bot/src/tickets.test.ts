import assert from "node:assert/strict";
import { beforeEach, test } from "node:test";
import {
  type DutyStore,
  maxOpenTickets,
  maxTicketsAnHour,
  type TeamPost,
  type Ticket,
  type TicketDesk,
  type TicketForm,
  type TicketStore,
  Tickets,
} from "./tickets.ts";

const form: TicketForm = {
  authorId: "author",
  subject: "The lobby does not start",
  release: "2.1.0",
  text: "It stays on Preparing",
};

/** The database, in memory. */
class FakeStore implements TicketStore, DutyStore {
  tickets = new Map<number, Ticket>();
  helpers = new Set<string>();

  async add({ authorId, subject }: TicketForm, openedAt: Date) {
    const ticket: Ticket = {
      id: this.tickets.size + 1,
      authorId,
      subject,
      threadId: undefined,
      teamPost: undefined,
      takenBy: undefined,
      openedAt,
      closed: false,
    };
    this.tickets.set(ticket.id, ticket);
    return ticket;
  }
  async remove(id: number) {
    this.tickets.delete(id);
  }
  async find(id: number) {
    return this.tickets.get(id);
  }
  async ofThread(threadId: string) {
    return [...this.tickets.values()].find(
      (ticket) => ticket.threadId === threadId,
    );
  }
  async openOnes(authorId?: string) {
    return [...this.tickets.values()].filter(
      (ticket) => !ticket.closed && (!authorId || ticket.authorId === authorId),
    );
  }
  async setThread(id: number, threadId: string) {
    this.change(id, { threadId });
  }
  async setTeamPost(id: number, teamPost: TeamPost) {
    this.change(id, { teamPost });
  }
  async take(id: number, takenBy: string) {
    const ticket = this.tickets.get(id);
    if (!ticket || ticket.takenBy || ticket.closed) return false;
    this.change(id, { takenBy });
    return true;
  }
  async close(id: number) {
    this.change(id, { closed: true });
  }
  async setOnDuty(userId: string, onDuty: boolean) {
    if (onDuty) this.helpers.add(userId);
    else this.helpers.delete(userId);
  }
  async onDuty() {
    return [...this.helpers];
  }

  private change(id: number, to: Partial<Ticket>) {
    const ticket = this.tickets.get(id);
    assert.ok(ticket);
    this.tickets.set(id, { ...ticket, ...to });
  }
}

/** The Discord server, which only notes what is asked of it. */
class FakeDesk implements TicketDesk {
  threads = new Set<string>();
  team: { ticket: number; helpers: string[] }[] = [];
  refreshed: Ticket[] = [];
  inside: string[] = [];
  told: string[] = [];
  notTold: string[] = [];
  withRole = new Set(["helper", "second"]);
  /** The calls that fail, by name. */
  failing = new Set<keyof TicketDesk>();
  /** Runs while a helper is let in. */
  meanwhile = async () => {};

  async openThread({ id }: Ticket) {
    this.tries("openThread");
    this.threads.add(`thread-${id}`);
    return `thread-${id}`;
  }
  async isOpen(threadId: string) {
    return this.threads.has(threadId);
  }
  async tellTeam({ id }: Ticket, _: TicketForm, helpers: string[]) {
    this.tries("tellTeam");
    this.team.push({ ticket: id, helpers });
    return { channelId: "team", messageId: `post-${id}` };
  }
  async sayTeamNotTold(threadId: string) {
    this.notTold.push(threadId);
  }
  async refreshTeamPost(ticket: Ticket) {
    this.tries("refreshTeamPost");
    this.refreshed.push(ticket);
  }
  async letIn(threadId: string, helperId: string) {
    this.inside.push(`${helperId} in ${threadId}`);
    await this.meanwhile();
  }
  async sayWhoHelps({ id }: Ticket, helperId: string) {
    this.tries("sayWhoHelps");
    this.told.push(`${helperId} helps in ${id}`);
  }
  async closeThread(threadId: string) {
    this.threads.delete(threadId);
  }
  async isHelper(userId: string) {
    this.tries("isHelper");
    return this.withRole.has(userId);
  }

  private tries(call: keyof TicketDesk) {
    if (this.failing.has(call)) throw new Error(`${call} fails today`);
  }
}

function must<Thing>(thing: Thing | undefined): Thing {
  assert.ok(thing);
  return thing;
}

let store: FakeStore;
let desk: FakeDesk;
let tickets: Tickets;
let problems: string[];
let time: number;

beforeEach(() => {
  store = new FakeStore();
  desk = new FakeDesk();
  problems = [];
  time = 0;
  tickets = new Tickets(
    store,
    store,
    desk,
    () => new Date(time),
    (problem) => problems.push(problem),
  );
});

test("a new ticket mentions those on duty, and nobody else", async () => {
  await tickets.setOnDuty("helper", true);
  await tickets.setOnDuty("second", true);
  await tickets.setOnDuty("second", false);

  const opened = await tickets.open(form);

  assert.equal(opened.kind, "opened");
  assert.deepEqual(desk.team, [{ ticket: 1, helpers: ["helper"] }]);
  assert.equal(opened.kind === "opened" && opened.onDuty, 1);
});

test("whoever lost the helpers' role is mentioned no more, also when they get it back", async () => {
  await tickets.setOnDuty("helper", true);
  desk.withRole.delete("helper");
  await tickets.open(form);
  desk.withRole.add("helper");
  await tickets.open(form);

  assert.deepEqual(
    desk.team.map(({ helpers }) => helpers),
    [[], []],
  );
});

test("a ticket without a thread leaves nothing behind", async () => {
  desk.failing.add("openThread");

  await assert.rejects(tickets.open(form), /openThread fails today/);

  assert.equal(store.tickets.size, 0);
});

test("a ticket stands also when the team cannot be told, and its thread says so", async () => {
  await tickets.setOnDuty("helper", true);
  desk.failing.add("tellTeam");

  const opened = await tickets.open(form);

  assert.ok(opened.kind === "opened" && opened.onDuty === undefined);
  assert.deepEqual(desk.notTold, ["thread-1"]);
  assert.equal(problems.length, 1);

  // Not while it may still be on its way, and only once.
  desk.failing.clear();
  await tickets.makeUp();
  assert.deepEqual(desk.team, []);
  time += 60_000;
  await tickets.makeUp();
  await tickets.makeUp();
  assert.deepEqual(desk.team, [{ ticket: 1, helpers: ["helper"] }]);
});

test("while Discord does not say who helps, those on duty are mentioned all the same", async () => {
  await tickets.setOnDuty("helper", true);
  desk.failing.add("isHelper");

  await tickets.open(form);

  assert.deepEqual(desk.team, [{ ticket: 1, helpers: ["helper"] }]);
});

test("what a restart left without a thread goes, and what has lost it is closed", async () => {
  await store.add({ ...form, authorId: "b" }, new Date(0));
  await tickets.open(form);
  store.tickets.set(2, { ...must(store.tickets.get(2)), teamPost: undefined });
  desk.threads.clear();
  time += 60_000;

  await tickets.makeUp();

  assert.equal(store.tickets.get(1), undefined);
  assert.equal(store.tickets.get(2)?.closed, true);
});

test("nobody opens one ticket after the other, or several at once", async () => {
  const [first, second] = await Promise.all([
    tickets.open(form),
    tickets.open(form),
  ]);
  assert.deepEqual([first.kind, second.kind], ["opened", "too-fast"]);

  for (let count = 1; count < maxTicketsAnHour; count++) {
    await tickets.close(must(store.tickets.get(count)));
    assert.equal((await tickets.open(form)).kind, "opened");
  }
  await tickets.close(must(store.tickets.get(maxTicketsAnHour)));
  assert.equal((await tickets.open(form)).kind, "too-fast");

  time += 60 * 60_000;
  assert.equal((await tickets.open(form)).kind, "opened");
});

test("somebody with many open tickets closes one first; threads deleted by hand do not count", async () => {
  for (let count = 0; count < maxOpenTickets; count++) await tickets.open(form);
  const refused = await tickets.open(form);
  assert.equal(refused.kind, "too-many");
  assert.equal(
    refused.kind === "too-many" && refused.open.length,
    maxOpenTickets,
  );
  assert.equal((await tickets.open({ ...form, authorId: "b" })).kind, "opened");

  desk.threads.delete("thread-2");

  assert.equal((await tickets.open(form)).kind, "opened");
  assert.equal(store.tickets.get(2)?.closed, true);
});

test("the first helper takes a ticket, others join", async () => {
  await tickets.open(form);

  const first = await tickets.take(1, "helper");
  const second = await tickets.take(1, "second");

  assert.deepEqual(first, { how: "taken", threadId: "thread-1" });
  assert.deepEqual(second, { how: "joined", threadId: "thread-1" });
  assert.deepEqual(desk.inside, ["helper in thread-1", "second in thread-1"]);
  assert.deepEqual(desk.told, ["helper helps in 1"]);
  assert.equal(desk.refreshed.at(-1)?.takenBy, "helper");
  assert.deepEqual(await tickets.waiting(), []);
});

test("a ticket that is closed while a helper takes it stays closed", async () => {
  await tickets.open(form);
  desk.meanwhile = () => tickets.close(must(store.tickets.get(1)));

  assert.equal(await tickets.take(1, "helper"), undefined);

  assert.equal(desk.threads.size, 0);
  assert.deepEqual(desk.told, []);
  assert.equal(desk.refreshed.at(-1)?.closed, true);
});

test("a team's post that cannot be changed keeps no ticket from closing", async () => {
  await tickets.open(form);
  desk.failing.add("refreshTeamPost");

  await tickets.close(must(store.tickets.get(1)));

  assert.equal(desk.threads.size, 0);
  assert.equal(problems.length, 1);
});

test("nobody takes a ticket whose thread is gone", async () => {
  await tickets.open(form);
  desk.threads.clear();

  assert.equal(await tickets.take(1, "helper"), undefined);
  assert.equal(desk.refreshed.at(-1)?.closed, true);
  assert.equal(await tickets.take(99, "helper"), undefined);
});

test("the author and helpers close a ticket, others do not", async () => {
  await tickets.open(form);
  assert.equal(await tickets.closable("thread-1", "stranger"), "notYours");
  assert.equal(await tickets.closable("elsewhere", "author"), "elsewhere");
  assert.ok(typeof (await tickets.closable("thread-1", "helper")) === "object");
  const ticket = await tickets.closable("thread-1", "author");
  assert.ok(typeof ticket === "object");

  await tickets.close(ticket);

  assert.equal(store.tickets.get(1)?.closed, true);
  assert.equal(desk.threads.size, 0);
  assert.equal(desk.refreshed.at(-1)?.closed, true);
});
