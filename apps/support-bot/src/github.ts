import type { GithubUser } from "./agreement.ts";
import type { Release } from "./changelog.ts";

/** OgCloud's own repository. */
export const repository = "Jevzo/ogcloud";

const timeoutMillis = 10_000;
/** More than ever come out while the bot is away. */
const newestReleases = 20;
/** What GitHub admits as a name; anything else would ask for another of its addresses. */
const possible = /^[a-z\d][a-z\d-]{0,38}$/i;

/** GitHub answers no more questions for now; it takes 60 an hour from one address. */
export class GithubBusy extends Error {}

/** The account of a person called [name], by GitHub's public API; none when there is no such person. */
export async function findGithubUser(
  name: string,
): Promise<GithubUser | undefined> {
  if (!possible.test(name)) return undefined;
  const user = await ask(`users/${name}`);
  if (!user) return undefined;
  const { id, login, type } = user as Record<string, unknown>;
  if (type !== "User") return undefined;
  if (typeof id !== "number" || typeof login !== "string")
    throw new Error("GitHub's answer names no account");
  return { id, name: login };
}

/** OgCloud's newest releases. GitHub keeps drafts to itself, so these are all public. */
export async function findReleases(): Promise<Release[]> {
  const releases = await ask(
    `repos/${repository}/releases?per_page=${newestReleases}`,
  );
  if (!Array.isArray(releases))
    throw new Error("GitHub's answer holds no releases");
  return releases.map(releaseOf);
}

function releaseOf(given: Record<string, unknown>): Release {
  const { id, tag_name, html_url, body, published_at } = given;
  if (
    typeof id !== "number" ||
    typeof tag_name !== "string" ||
    typeof html_url !== "string" ||
    typeof published_at !== "string"
  )
    throw new Error("GitHub's answer holds a release in no known form");
  return {
    id,
    version: tag_name.replace(/^v/, ""),
    address: html_url,
    notes: typeof body === "string" ? body : "",
    publishedAt: new Date(published_at),
  };
}

/** What GitHub's public API says at [path]; nothing for what it does not know. */
async function ask(path: string): Promise<unknown> {
  const answer = await fetch(`https://api.github.com/${path}`, {
    headers: { accept: "application/vnd.github+json" },
    signal: AbortSignal.timeout(timeoutMillis),
  });
  if (answer.status === 404) return undefined;
  if (answer.status === 403 || answer.status === 429)
    throw new GithubBusy("GitHub answers no more questions for now");
  if (!answer.ok) throw new Error(`GitHub answered ${answer.status}`);
  return answer.json();
}
