import type { GithubUser } from "./agreement.ts";

const timeoutMillis = 10_000;
/** What GitHub admits as a name; anything else would ask for another of its addresses. */
const possible = /^[a-z\d][a-z\d-]{0,38}$/i;

/** GitHub answers no more questions for now; it takes 60 an hour from one address. */
export class GithubBusy extends Error {}

/** The account of a person called [name], by GitHub's public API; none when there is no such person. */
export async function findGithubUser(
  name: string,
): Promise<GithubUser | undefined> {
  if (!possible.test(name)) return undefined;
  const answer = await fetch(`https://api.github.com/users/${name}`, {
    headers: { accept: "application/vnd.github+json" },
    signal: AbortSignal.timeout(timeoutMillis),
  });
  if (answer.status === 404) return undefined;
  if (answer.status === 403 || answer.status === 429)
    throw new GithubBusy("GitHub answers no more questions for now");
  if (!answer.ok) throw new Error(`GitHub answered ${answer.status}`);
  const { id, login, type } = (await answer.json()) as Record<string, unknown>;
  if (type !== "User") return undefined;
  if (typeof id !== "number" || typeof login !== "string")
    throw new Error("GitHub's answer names no account");
  return { id, name: login };
}
