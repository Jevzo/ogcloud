/** A release of OgCloud that everybody can get. */
export interface Release {
  id: number;
  version: string;
  address: string;
  /** As GitHub has them, in Markdown. */
  notes: string;
  publishedAt: Date;
}

export interface ChangelogStore {
  /** When the newest release came out that needs no post any more; none before the first look. */
  postedUntil(): Promise<Date | undefined>;
  setPostedUntil(time: Date): Promise<void>;
}

/** What the changelog needs of the Discord server. */
export interface ChangelogDesk {
  /** Whether an admin chose a channel for it. */
  hasChangelog(): Promise<boolean>;
  postRelease(release: Release): Promise<void>;
}

/** Tells the server of each new release, once. */
export class Changelog {
  private readonly store: ChangelogStore;
  private readonly desk: ChangelogDesk;
  private readonly releases: () => Promise<Release[]>;

  constructor(
    store: ChangelogStore,
    desk: ChangelogDesk,
    releases: () => Promise<Release[]>,
  ) {
    this.store = store;
    this.desk = desk;
    this.releases = releases;
  }

  /** Posts what came out since the last look, the oldest first. Whatever was out at the first one is no news. */
  async catchUp(): Promise<void> {
    if (!(await this.desk.hasChangelog())) return;
    const releases = (await this.releases()).toSorted(
      (one, other) => one.publishedAt.getTime() - other.publishedAt.getTime(),
    );
    const until = await this.store.postedUntil();
    if (!until) {
      const newest = releases.at(-1)?.publishedAt ?? new Date(0);
      await this.store.setPostedUntil(newest);
      return;
    }
    for (const release of releases) {
      if (release.publishedAt <= until) continue;
      await this.desk.postRelease(release);
      await this.store.setPostedUntil(release.publishedAt);
    }
  }
}

/** The notes without what only GitHub's own page needs: the version on top, the commits, and room between the lines. */
export const releaseNotes = (notes: string) =>
  notes
    .replaceAll("\r\n", "\n")
    .replace(/^## \[?v?\d.*\n/, "")
    .replaceAll(/ \(\[[\da-f]{7,40}\]\([^)]*\/commit\/[^)]*\)\)/g, "")
    .replaceAll(/^\* /gm, "- ")
    .replaceAll(/\n{3,}/g, "\n\n")
    .replaceAll(/^(#+ .*)\n+/gm, "$1\n")
    .trim();
