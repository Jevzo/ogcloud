import { createHash } from "node:crypto";

/** What contributors accept, word by word (D-0385). */
export interface AgreementText {
  version: number;
  text: string;
  /** Tells for good which text somebody accepted, whatever becomes of the file. */
  sha256: string;
}

export function agreementText(text: string): AgreementText {
  const version = /^Version (\d+)$/m.exec(text)?.[1];
  if (version === undefined) throw new Error("the agreement names no version");
  return {
    version: Number(version),
    text,
    sha256: createHash("sha256").update(text).digest("hex"),
  };
}

/** Somebody's acceptance, as it is stored. */
export interface Agreement {
  id: number;
  discordId: string;
  discordName: string;
  realName: string;
  githubId: number;
  githubName: string;
  version: number;
  acceptedAt: Date;
  /** The post about it in the private channel; none while that failed. */
  messageId: string | undefined;
}

export type NewAgreement = Omit<Agreement, "id" | "version" | "messageId">;

export interface GithubUser {
  id: number;
  name: string;
}

export interface AgreementStore {
  save(agreement: NewAgreement, text: AgreementText): Promise<Agreement>;
  posted(id: number, messageId: string): Promise<void>;
  /** The newest one of somebody on Discord. */
  ofDiscordUser(discordId: string): Promise<Agreement | undefined>;
  /** The newest one for an account at GitHub. */
  ofGithubUser(githubId: number): Promise<Agreement | undefined>;
}

/** What follows from an acceptance on the server. */
export interface AgreementDesk {
  /** Posts it in the private channel and answers with the message's id. */
  post(agreement: Agreement, text: AgreementText): Promise<string>;
  giveRole(discordId: string): Promise<void>;
}

export type Accepted =
  /** Not complete while the post or the role is missing; accepting is over anyway. */
  | { kind: "accepted"; agreement: Agreement; complete: boolean }
  | { kind: "no-such-account" }
  | { kind: "taken" };

export interface Acceptance {
  discordId: string;
  discordName: string;
  realName: string;
  github: string;
}

export class Contributors {
  readonly text: AgreementText;
  private readonly store: AgreementStore;
  private readonly desk: AgreementDesk;
  private readonly findGithubUser: (
    name: string,
  ) => Promise<GithubUser | undefined>;
  private readonly now: () => Date;
  private readonly report: (problem: string, error: unknown) => void;

  constructor(
    text: AgreementText,
    store: AgreementStore,
    desk: AgreementDesk,
    findGithubUser: (name: string) => Promise<GithubUser | undefined>,
    now: () => Date,
    report: (problem: string, error: unknown) => void,
  ) {
    this.text = text;
    this.store = store;
    this.desk = desk;
    this.findGithubUser = findGithubUser;
    this.now = now;
    this.report = report;
  }

  async accept(given: Acceptance): Promise<Accepted> {
    const account = await this.findGithubUser(githubName(given.github));
    if (!account) return { kind: "no-such-account" };
    const holder = await this.store.ofGithubUser(account.id);
    if (holder && holder.discordId !== given.discordId)
      return { kind: "taken" };
    const agreement = await this.store.save(
      {
        discordId: given.discordId,
        discordName: given.discordName,
        realName: given.realName.trim(),
        githubId: account.id,
        githubName: account.name,
        acceptedAt: this.now(),
      },
      this.text,
    );
    const complete = await this.complete(agreement);
    return { kind: "accepted", agreement, complete };
  }

  /** What somebody accepted before. Makes up for a post or a role that is missing, as after they left and came back. */
  async acceptedBy(discordId: string): Promise<Agreement | undefined> {
    const agreement = await this.store.ofDiscordUser(discordId);
    if (agreement) await this.complete(agreement);
    return agreement;
  }

  /** Whether whoever opened a pull request agreed, and when. */
  async ofGithubAccount(name: string): Promise<Agreement | undefined> {
    const account = await this.findGithubUser(githubName(name));
    return account && this.store.ofGithubUser(account.id);
  }

  private async complete(agreement: Agreement): Promise<boolean> {
    try {
      if (agreement.messageId === undefined)
        await this.store.posted(
          agreement.id,
          await this.desk.post(agreement, this.text),
        );
      await this.desk.giveRole(agreement.discordId);
      return true;
    } catch (error) {
      this.report("an agreement has no post or no role yet", error);
      return false;
    }
  }
}

/** The name alone, also of a pasted address or a mention. */
export function githubName(typed: string): string {
  return typed
    .trim()
    .replace(/^(?:https?:\/\/)?(?:www\.)?github\.com\//i, "")
    .replace(/^@/, "")
    .replace(/[/?#].*$/, "");
}
