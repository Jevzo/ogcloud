import { DocsIndex, type DocsPage, type Hit } from "./search.ts";

const timeoutMillis = 20_000;

/** The docs, read from the site again and again; what was read last counts while the site does not answer. */
export class Docs {
  private index: DocsIndex | undefined;

  private readonly address: string;

  constructor(address: string) {
    this.address = address;
  }

  async refresh(): Promise<void> {
    const answer = await fetch(this.address, {
      signal: AbortSignal.timeout(timeoutMillis),
    });
    if (!answer.ok) throw new Error(`the docs answered ${answer.status}`);
    const pages: unknown = await answer.json();
    if (!isPages(pages))
      throw new Error("the docs' texts are in no known form");
    this.index = new DocsIndex(pages);
  }

  /** None while the docs were never read. */
  search(question: string): Hit[] | undefined {
    return this.index?.search(question);
  }

  /** The address of a page or a section on the site. */
  addressOf(path: string): string {
    return new URL(path, this.address).href;
  }
}

function isPages(value: unknown): value is DocsPage[] {
  return (
    Array.isArray(value) &&
    value.length > 0 &&
    value.every(
      (page) =>
        typeof page.url === "string" &&
        typeof page.title === "string" &&
        Array.isArray(page.headings) &&
        Array.isArray(page.contents),
    )
  );
}
