/** A request for help, which is a private thread that its author and the helpers see (D-0384). */
export interface Ticket {
  id: number;
  authorId: string;
  subject: string;
  threadId: string | undefined;
  /** The post that tells the team; none while that failed. */
  teamMessageId: string | undefined;
  takenBy: string | undefined;
  openedAt: Date;
  closed: boolean;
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
  openOnes(authorId?: string): Promise<Ticket[]>;
  setThread(id: number, threadId: string): Promise<void>;
  setTeamMessage(id: number, messageId: string): Promise<void>;
  /** Makes somebody the one who helps, unless there is one already; whether they are it now. */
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
  /** Posts the ticket for the team, mentions [helpers] and answers with the message's id. */
  tellTeam(
    ticket: Ticket,
    form: TicketForm,
    helpers: string[],
  ): Promise<string>;
  /** Says in the thread that the team has to be asked by hand. */
  sayTeamNotTold(threadId: string): Promise<void>;
  /** Brings the team's post up to date. */
  refreshTeamPost(ticket: Ticket): Promise<void>;
  letIn(ticket: Ticket, helperId: string, first: boolean): Promise<void>;
  closeThread(threadId: string): Promise<void>;
  isHelper(userId: string): Promise<boolean>;
}

export type Opened =
  | { kind: "opened"; ticket: Ticket; onDuty: number }
  | { kind: "too-many"; open: Ticket[] };

export const maxOpenTickets = 3;

export class Tickets {
  private readonly store: TicketStore;
  private readonly duty: DutyStore;
  private readonly desk: TicketDesk;
  private readonly now: () => Date;
  private readonly report: (problem: string, error: unknown) => void;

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
  }

  async open(form: TicketForm): Promise<Opened> {
    const open = await this.stillOpen(form.authorId);
    if (open.length >= maxOpenTickets) return { kind: "too-many", open };

    const added = await this.store.add(form, this.now());
    let threadId: string;
    try {
      threadId = await this.desk.openThread(added, form);
    } catch (error) {
      await this.store.remove(added.id);
      throw error;
    }
    await this.store.setThread(added.id, threadId);
    const ticket = { ...added, threadId };

    const helpers = await this.helpersOnDuty();
    try {
      const messageId = await this.desk.tellTeam(ticket, form, helpers);
      await this.store.setTeamMessage(ticket.id, messageId);
      return {
        kind: "opened",
        ticket: { ...ticket, teamMessageId: messageId },
        onDuty: helpers.length,
      };
    } catch (error) {
      this.report("the team was not told of a ticket", error);
      await this.desk.sayTeamNotTold(threadId);
      return { kind: "opened", ticket, onDuty: helpers.length };
    }
  }

  /** Lets a helper into the thread; the first one is the one who helps. None for a ticket that is over. */
  async take(
    id: number,
    helperId: string,
  ): Promise<{ how: "taken" | "joined"; threadId: string } | undefined> {
    const ticket = await this.store.find(id);
    if (!ticket?.threadId || ticket.closed) return undefined;
    if (!(await this.desk.isOpen(ticket.threadId))) {
      await this.finish(ticket);
      return undefined;
    }
    const first = await this.store.take(id, helperId);
    await this.desk.letIn(ticket, helperId, first);
    if (first)
      await this.desk.refreshTeamPost({ ...ticket, takenBy: helperId });
    return { how: first ? "taken" : "joined", threadId: ticket.threadId };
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
      if (await this.desk.isHelper(userId)) helpers.push(userId);
      else await this.duty.setOnDuty(userId, false);
    return helpers;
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
    await this.desk.refreshTeamPost({ ...ticket, closed: true });
  }
}
