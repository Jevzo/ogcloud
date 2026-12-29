import type {
  AssigneeView,
  CaseCommentView,
  CaseCounts,
  CaseDetailsView,
  CaseView,
  CloseCaseRequest,
} from "@ogcloud/api-client";
import { HttpStatus } from "../http.ts";
import * as first from "../mocks/cases.ts";
import { MODERATORS } from "../mocks/moderation.ts";
import { iso } from "../timing.ts";
import { gone, Refusal } from "./refusal.ts";

const { mira: ME } = MODERATORS;

/** The demo's cases, by the rules of the API (`Cases.kt`); its visitor sets moderation up, so nobody overrules them. */
export class Cases {
  readonly #now: () => number;
  readonly #newId: () => string;
  #cases = structuredClone(first.cases);

  constructor(now: () => number, newId: () => string) {
    this.#now = now;
    this.#newId = newId;
  }

  list = (query: URLSearchParams): CaseView[] =>
    first.casesBy(this.#cases, query);

  counts = (): CaseCounts => first.countsOf(this.#cases);

  assignees = (): AssigneeView[] => first.caseAssignees;

  get(id: string): CaseDetailsView {
    return (
      this.#cases.find((details) => details.case.id === id) ?? gone("case")
    );
  }

  /** The visitor's case about this player, which their punishments are given for. */
  mineAbout(uuid: string): string | null {
    const mine = this.#cases.find(
      (details) => details.case.mine && details.case.playerUuid === uuid,
    );
    return mine?.case.id ?? null;
  }

  take = (id: string): CaseView => this.assign(id, ME.actor);

  assign(id: string, actor: string): CaseView {
    const assignee =
      first.caseAssignees.find(({ who }) => who.actor === actor) ??
      gone("moderator");
    return this.#change(id, {
      state: "TAKEN",
      holder: assignee.who,
      mine: assignee.who.actor === ME.actor,
      takenAt: iso(this.#now()),
    });
  }

  release = (id: string): CaseView =>
    this.#change(id, {
      state: "OPEN",
      holder: null,
      mine: false,
      takenAt: null,
    });

  close = (id: string, { outcome }: CloseCaseRequest): CaseView =>
    this.#change(id, {
      state: "CLOSED",
      holder: null,
      mine: false,
      takenAt: null,
      closedAt: iso(this.#now()),
      closedBy: ME,
      outcome,
    });

  comment(id: string, text: string): CaseCommentView {
    const comment = {
      id: this.#newId(),
      text,
      writtenBy: ME,
      writtenAt: iso(this.#now()),
    };
    const { comments } = this.get(id);
    this.#replace(id, { comments: [...comments, comment] });
    return comment;
  }

  deleteComment(id: string, comment: string): void {
    const { comments } = this.get(id);
    this.#replace(id, { comments: comments.filter((c) => c.id !== comment) });
  }

  deleteFile(id: string, file: string): void {
    const { files } = this.get(id);
    this.#replace(id, { files: files.filter((f) => f.id !== file) });
  }

  delete(id: string): void {
    this.get(id);
    this.#cases = this.#cases.filter((details) => details.case.id !== id);
  }

  #change(id: string, change: Partial<CaseView>): CaseView {
    const { case: view } = this.get(id);
    if (view.state === "CLOSED")
      throw new Refusal(HttpStatus.CONFLICT, `Case #${view.number} is closed`);
    const changed = { ...view, ...change };
    this.#replace(id, { case: changed });
    return changed;
  }

  #replace(id: string, change: Partial<CaseDetailsView>): void {
    this.#cases = this.#cases.map((details) =>
      details.case.id === id ? { ...details, ...change } : details,
    );
  }
}
