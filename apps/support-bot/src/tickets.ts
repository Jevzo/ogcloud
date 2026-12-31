import { Throttle } from "./throttle.ts";

/** A request for help, which is a private thread that its author and the helpers see (D-0384). */
export interface Ticket {
  id: number;
  authorId: string;
  subject: string;
  /** None for the moment it takes to make the thread. */
  threadId: string | undefined;
  /** Where the team was told of it; none while that failed. */
  teamPost: TeamPost | undefined;
  takenBy: string | undefined;
  openedAt: Date;
  closed: boolean;
}

export interface TeamPost {
  channelId: string;
  messageId: string;
}

export interface TicketForm {
  authorId: string;
  subject: string;
  release: string;
  text: string;
}

export interface TicketStore {
  add(form: TicketForm, openedAt: Date): Promise<Ticket>;
  remove(id: number): Promise<void>;
  find(id: number): Promise<Ticket | undefined>;
  ofThread(threadId: string): Promise<Ticket | undefined>;
  /** The oldest first. */
  openOnes(authorId?: string): Promise<Ticket[]>;
  setThread(id: number, threadId: string): Promise<void>;
  setTeamPost(id: number, post: TeamPost): Promise<void>;
  /** Makes somebody the one who helps, unless there is one already or the ticket is closed; whether they are it now. */
  take(id: number, helperId: string): Promise<boolean>;
  close(id: number, closedAt: Date): Promise<void>;
}

export interface DutyStore {
  setOnDuty(userId: string, onDuty: boolean): Promise<void>;
  onDuty(): Promise<string[]>;
}

/** What tickets need of the Discord server. */
export interface TicketDesk {
  /** Opens the thread with what the author wrote and answers with its id. */
  openThread(ticket: Ticket, form: TicketForm): Promise<string>;
  /** Whether the thread is there and nobody locked it by hand. */
  isOpen(threadId: string): Promise<boolean>;
  /** Posts the ticket for the team and mentions [helpers]. */
  tellTeam(
    ticket: Ticket,
    form: TicketForm,
    helpers: string[],
  ): Promise<TeamPost>;
  /** Says in the thread that the team has to be asked by hand. */
  sayTeamNotTold(threadId: string): Promise<void>;
  /** Brings the team's post up to date. */
  refreshTeamPost(ticket: Ticket): Promise<void>;
  letIn(threadId: string, helperId: string): Promise<void>;
  /** Tells the author who helps them. */
  sayWhoHelps(ticket: Ticket, helperId: string): Promise<void>;
  closeThread(threadId: string): Promise<void>;
  isHelper(userId: string): Promise<boolean>;
}

export type Opened =
  /** [onDuty] is how many were mentioned; none when the team could not be told. */
  | { kind: "opened"; ticket: Ticket; onDuty: number | undefined }
  | { kind: "too-many"; open: Ticket[] }
  | { kind: "too-fast" };

export const maxOpenTickets = 3;
/** Each one mentions everybody on duty. */
export const maxTicketsAnHour = 5;
/** Until then a ticket without a thread or a post may still be on its way to them. */
const underWay = 60_000;

export class Tickets {
  private readonly store: TicketStore;
  private readonly duty: DutyStore;
  private readonly desk: TicketDesk;
  private readonly now: () => Date;
  private readonly report: (problem: string, error: unknown) => void;
  private readonly pace: Throttle;
  /** Those whose ticket is being opened right now, so that several forms at once do not pass the limit. */
  private readonly opening = new Set<string>();

  constructor(
    store: TicketStore,
    duty: DutyStore,
    desk: TicketDesk,
    now: () => Date,
    report: (problem: string, error: unknown) => void,
  ) {
    this.store = store;
    this.duty = duty;
    this.desk = desk;
    this.now = now;
    this.report = report;
    this.pace = new Throttle(maxTicketsAnHour, now);
  }

  async open(form: TicketForm): Promise<Opened> {
    const { authorId } = form;
    if (this.opening.has(authorId)) return { kind: "too-fast" };
    this.opening.add(authorId);
    try {
      const open = await this.stillOpen(authorId);
      if (open.length >= maxOpenTickets) return { kind: "too-many", open };
      if (!this.pace.allows(authorId)) return { kind: "too-fast" };
      const ticket = await this.withThread(form);
      const onDuty = await this.tellTeam(ticket, form);
      if (onDuty === undefined)
        await this.tolerate(
          "a ticket does not say that the team was not told",
          () => this.desk.sayTeamNotTold(ticket.threadId),
        );
      return { kind: "opened", ticket, onDuty };
    } finally {
      this.opening.delete(authorId);
    }
  }

  /** Lets a helper into the thread; the first one is the one who helps. None for a ticket that is over. */
  async take(
    id: number,
    helperId: string,
  ): Promise<{ how: "taken" | "joined"; threadId: string } | undefined> {
    const ticket = await this.store.find(id);
    if (!ticket?.threadId || ticket.closed) return undefined;
    const { threadId } = ticket;
    if (!(await this.desk.isOpen(threadId))) {
      await this.finish(ticket);
      return undefined;
    }
    await this.desk.letIn(threadId, helperId);
    const first = await this.store.take(id, helperId);
    const now = await this.store.find(id);
    if (!now || now.closed) {
      // Closed in this very moment, and letting somebody in opened the thread again.
      await this.desk.closeThread(threadId);
      return undefined;
    }
    if (first)
      await this.tolerate("nobody told the author who helps", () =>
        this.desk.sayWhoHelps(now, helperId),
      );
    await this.refresh(now);
    return { how: first ? "taken" : "joined", threadId };
  }

  /** The ticket of a thread, as long as somebody may close it: its author or a helper. */
  async closable(
    threadId: string,
    userId: string,
  ): Promise<Ticket | "elsewhere" | "notYours"> {
    const ticket = await this.store.ofThread(threadId);
    if (!ticket) return "elsewhere";
    const allowed =
      ticket.authorId === userId || (await this.desk.isHelper(userId));
    return allowed ? ticket : "notYours";
  }

  async close(ticket: Ticket): Promise<void> {
    await this.finish(ticket);
    if (ticket.threadId) await this.desk.closeThread(ticket.threadId);
  }

  /** Open tickets nobody works on yet, the oldest first. */
  async waiting(): Promise<Ticket[]> {
    return (await this.store.openOnes()).filter(({ takenBy }) => !takenBy);
  }

  async setOnDuty(userId: string, onDuty: boolean): Promise<void> {
    await this.duty.setOnDuty(userId, onDuty);
  }

  /** Those who are on and still belong to the helpers; whoever left them is off from then on. */
  async helpersOnDuty(): Promise<string[]> {
    const helpers: string[] = [];
    for (const userId of await this.duty.onDuty())
      if (await this.stillHelps(userId)) helpers.push(userId);
      else await this.duty.setOnDuty(userId, false);
    return helpers;
  }

  /** Brings to an end what an outage or a restart cut off: tickets without a thread, and those the team never heard of. */
  async makeUp(): Promise<void> {
    const now = this.now().getTime();
    for (const ticket of await this.store.openOnes()) {
      const { id, threadId, teamPost, openedAt } = ticket;
      if (teamPost || now - openedAt.getTime() < underWay) continue;
      if (!threadId) await this.store.remove(id);
      else if (await this.desk.isOpen(threadId))
        // What its author wrote stands in the thread alone.
        await this.tellTeam(ticket, { ...ticket, release: "", text: "" });
      else await this.finish(ticket);
    }
  }

  private async withThread(form: TicketForm) {
    const added = await this.store.add(form, this.now());
    let threadId: string | undefined;
    try {
      threadId = await this.desk.openThread(added, form);
      await this.store.setThread(added.id, threadId);
      return { ...added, threadId };
    } catch (error) {
      const left = threadId;
      if (left)
        await this.tolerate("a thread belongs to no ticket", () =>
          this.desk.closeThread(left),
        );
      await this.tolerate("a ticket has no thread", () =>
        this.store.remove(added.id),
      );
      throw error;
    }
  }

  /** How many were mentioned; none when the team was not told. */
  private async tellTeam(
    ticket: Ticket,
    form: TicketForm,
  ): Promise<number | undefined> {
    return this.tolerate("the team was not told of a ticket", async () => {
      const helpers = await this.helpersOnDuty();
      const post = await this.desk.tellTeam(ticket, form, helpers);
      await this.store.setTeamPost(ticket.id, post);
      return helpers.length;
    });
  }

  /** While Discord does not say, whoever is on duty stays so. */
  private async stillHelps(userId: string): Promise<boolean> {
    const helps = await this.tolerate("somebody's role is not known", () =>
      this.desk.isHelper(userId),
    );
    return helps ?? true;
  }

  /** Somebody's open tickets, without those whose thread was deleted or locked by hand. */
  private async stillOpen(authorId: string): Promise<Ticket[]> {
    const open: Ticket[] = [];
    for (const ticket of await this.store.openOnes(authorId))
      if (ticket.threadId && (await this.desk.isOpen(ticket.threadId)))
        open.push(ticket);
      else await this.finish(ticket);
    return open;
  }

  private async finish(ticket: Ticket) {
    await this.store.close(ticket.id, this.now());
    await this.refresh({ ...ticket, closed: true });
  }

  private async refresh(ticket: Ticket) {
    await this.tolerate("a ticket's post is not up to date", () =>
      this.desk.refreshTeamPost(ticket),
    );
  }

  /** For what a ticket can do without: its failure is reported and stops nothing. */
  private async tolerate<Result>(
    problem: string,
    work: () => Promise<Result>,
  ): Promise<Result | undefined> {
    try {
      return await work();
    } catch (error) {
      this.report(problem, error);
      return undefined;
    }
  }
}
