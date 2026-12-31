import { createHash } from "node:crypto";
import { Throttle } from "./throttle.ts";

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

/** Enough of a text's hash to tell it from the others, and for people to compare. */
export const shortHash = (sha256: string) => sha256.slice(0, 12);

/** Somebody's acceptance, as it is stored. */
export interface Agreement {
  /** Whoever opens a pull request names it, which shows that the account at GitHub is theirs. */
  id: number;
  discordId: string;
  discordName: string;
  realName: string;
  githubId: number;
  githubName: string;
  version: number;
  textSha256: string;
  acceptedAt: Date;
  /** The post about it in the private channel; none while that failed. */
  messageId: string | undefined;
}

export type NewAgreement = Omit<
  Agreement,
  "id" | "version" | "textSha256" | "messageId"
>;

export interface GithubUser {
  id: number;
  name: string;
}

export interface AgreementStore {
  save(agreement: NewAgreement, text: AgreementText): Promise<Agreement>;
  posted(id: number, messageId: string): Promise<void>;
  /** The newest one of somebody on Discord. */
  ofDiscordUser(discordId: string): Promise<Agreement | undefined>;
  /** All that name an account at GitHub, the newest first. */
  ofGithubUser(githubId: number): Promise<Agreement[]>;
}

/** What follows from an acceptance on the server. */
export interface AgreementDesk {
  /** Posts it in the private channel and answers with the message's id. */
  post(agreement: Agreement): Promise<string>;
  giveRole(discordId: string): Promise<void>;
}

export type Accepted =
  /** Not complete while the post or the role is missing; accepting is over anyway. */
  | { kind: "accepted"; agreement: Agreement; complete: boolean }
  | { kind: "other-text" }
  | { kind: "no-name" }
  | { kind: "no-such-account" }
  | { kind: "too-fast" };

export interface Acceptance {
  discordId: string;
  discordName: string;
  realName: string;
  github: string;
  /** The short hash of the text they were shown. */
  shown: string;
}

const shortestName = 3;
/** GitHub answers 60 questions an hour, for everybody together. */
export const maxAcceptancesAnHour = 5;

export class Contributors {
  readonly text: AgreementText;
  private readonly store: AgreementStore;
  private readonly desk: AgreementDesk;
  private readonly findGithubUser: (
    name: string,
  ) => Promise<GithubUser | undefined>;
  private readonly now: () => Date;
  private readonly report: (problem: string, error: unknown) => void;
  private readonly pace: Throttle;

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
    this.pace = new Throttle(maxAcceptancesAnHour, now);
  }

  async accept(given: Acceptance): Promise<Accepted> {
    const { discordId, discordName, github, shown } = given;
    const realName = given.realName.trim();
    if (shown !== shortHash(this.text.sha256)) return { kind: "other-text" };
    if (realName.length < shortestName) return { kind: "no-name" };
    if (!this.pace.allows(discordId)) return { kind: "too-fast" };
    const account = await this.findGithubUser(githubName(github));
    if (!account) return { kind: "no-such-account" };

    const before = await this.store.ofDiscordUser(discordId);
    const same =
      before?.realName === realName &&
      before.githubId === account.id &&
      before.textSha256 === this.text.sha256;
    const agreement = same
      ? before
      : await this.store.save(
          {
            discordId,
            discordName,
            realName,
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

  /** Everybody who agreed under an account at GitHub. Anybody can name one, so the pull request's own number decides. */
  async ofGithubAccount(name: string): Promise<Agreement[]> {
    const account = await this.findGithubUser(githubName(name));
    return account ? this.store.ofGithubUser(account.id) : [];
  }

  private async complete(agreement: Agreement): Promise<boolean> {
    try {
      if (agreement.messageId === undefined)
        await this.store.posted(agreement.id, await this.desk.post(agreement));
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
