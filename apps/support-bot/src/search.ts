import { tellingPart, words } from "./words.ts";

/** A page's texts as the docs site publishes them (docs/site/src/routes/texts[.]json.ts). */
export interface DocsPage {
  url: string;
  title: string;
  description?: string;
  headings: { id: string; content: string }[];
  /** Paragraphs, and tables one row at a time, each with the table's head above it. */
  contents: { heading?: string; content: string; table?: string }[];
}

/** A section of the docs that fits a question, with what it says about it. */
export interface Hit {
  path: string;
  page: string;
  heading: string | undefined;
  snippets: string[];
}

/** Something the words of a question are looked up in. */
interface Text {
  /** How much each word counts here: one in the text itself more than one in the heading above it. */
  weights: Map<string, number>;
  length: number;
}

interface Block extends Text {
  path: string;
  page: string;
  heading: string | undefined;
  text: string;
  /** The page as a whole, since what a page is about is seldom said again in each of its paragraphs. */
  whole: Text;
  /** What the text quotes, such as an error message, in the form questions are compared in. */
  quotes: string[];
  topic: Topic | undefined;
}

const maxHits = 3;
const maxSnippets = 2;
/** How far behind the best one a further hit may be, and a further snippet behind its section's best. */
const closeEnough = 0.55;
/** The part of a question's weight that a text has to hold, or it is no answer. */
const minCovered = 0.4;

/** What a paragraph or a row starts with in bold, which is what it is about. */
const subjectWeight = 1;
const headingWeight = 0.8;
const titleWeight = 1;
const descriptionWeight = 0.3;
const pageTitleWeight = 5;
/** BM25's usual saturation, and less of its length penalty, since the texts are short anyway. */
const saturation = 1.2;
const lengthPenalty = 0.4;
const pageShare = 0.6;
/** A message that stands in the docs word by word is what somebody asks about. */
const quoteBonus = 2;

/** Pages about something of their own, which only those want who name it. */
interface Topic {
  pages: string;
  named: RegExp;
}
const topics: Topic[] = [
  { pages: "/api/", named: /\bapi\b|\bhttp\b|endpoint|curl|oauth|\btoken\b/i },
  {
    pages: "/plugins/",
    named: /plugin|\bsdk\b|\bapi\b|java|kotlin|\bmod\b|exception/i,
  },
  {
    pages: "/run/bedrock",
    named: /bedrock|geyser|floodgate|phone|console|pocket/i,
  },
  { pages: "/run/desktop-app", named: /desktop|\bapp\b|tray/i },
  { pages: "/run/hetzner", named: /hetzner|terraform/i },
  { pages: "/install/hetzner", named: /hetzner|terraform/i },
  { pages: "/run/version-notes", named: /alpha|\b2\.\d/i },
];
const unnamedTopic = 0.55;

const quoted = /"([^"]+)"|“([^”]+)”|`([^`]+)`/g;

export class DocsIndex {
  private readonly blocks: Block[];
  private readonly containing = new Map<string, number>();
  private readonly blockLength: number;
  private readonly pageLength: number;

  constructor(pages: DocsPage[]) {
    this.blocks = pages.flatMap(blocksOf);
    for (const { weights } of this.blocks)
      for (const word of weights.keys())
        this.containing.set(word, (this.containing.get(word) ?? 0) + 1);
    this.blockLength = meanLength(this.blocks);
    this.pageLength = meanLength([
      ...new Set(this.blocks.map(({ whole }) => whole)),
    ]);
  }

  /** The sections that answer [question] best, the best one first; none when the docs say nothing about it. */
  search(question: string): Hit[] {
    const telling = tellingPart(question);
    const asked = words(telling);
    const distinct = [...new Set(asked)];
    const wholeQuestion = ` ${asked.join(" ")} `;
    const total = distinct.reduce((sum, word) => sum + this.rarity(word), 0);

    const found = this.blocks
      .map((block) => {
        const covered = distinct
          .filter((word) => block.weights.has(word))
          .reduce((sum, word) => sum + this.rarity(word), 0);
        const quotes = block.quotes.filter((quote) =>
          wholeQuestion.includes(` ${quote} `),
        );
        const bonus = quotes
          .flatMap((quote) => quote.split(" "))
          .reduce((sum, word) => sum + this.rarity(word), 0);
        return {
          block,
          fits: quotes.length > 0 || covered >= total * minCovered,
          score:
            (block.topic?.named.test(telling) === false ? unnamedTopic : 1) *
            (this.score(block, this.blockLength, distinct) +
              pageShare * this.score(block.whole, this.pageLength, distinct) +
              quoteBonus * bonus),
        };
      })
      .filter(({ fits, score }) => fits && score > 0)
      .sort((a, b) => b.score - a.score);

    const sections = [
      ...Map.groupBy(found, ({ block }) => block.path).values(),
    ].slice(0, maxHits);
    const best = sections[0]?.[0]?.score ?? 0;
    return sections.flatMap((section) => {
      const [first] = section;
      if (!first || first.score < best * closeEnough) return [];
      const { path, page, heading } = first.block;
      const snippets = section
        .filter(({ score }) => score >= first.score * closeEnough)
        .slice(0, maxSnippets)
        .map(({ block }) => block.text);
      return [{ path, page, heading, snippets }];
    });
  }

  private score(
    { weights, length }: Text,
    usual: number,
    asked: string[],
  ): number {
    const share = 1 - lengthPenalty + lengthPenalty * (length / usual);
    return asked.reduce((sum, word) => {
      const weight = weights.get(word) ?? 0;
      return (
        sum +
        (this.rarity(word) * weight * (saturation + 1)) /
          (weight + saturation * share)
      );
    }, 0);
  }

  /** What few texts hold says more about a question; what none holds counts as much as the rarest. */
  private rarity(word: string): number {
    const containing = this.containing.get(word) ?? 1;
    return Math.log(
      1 + (this.blocks.length - containing + 0.5) / (containing + 0.5),
    );
  }
}

const meanLength = (texts: Text[]) =>
  texts.reduce((sum, { length }) => sum + length, 0) /
  Math.max(1, texts.length);

function count(into: Text, from: string[], weight: number) {
  for (const word of from)
    into.weights.set(word, (into.weights.get(word) ?? 0) + weight);
}

function blocksOf(page: DocsPage): Block[] {
  const whole: Text = { weights: new Map(), length: 0 };
  count(whole, words(page.title), pageTitleWeight);
  const headings = new Map(
    page.headings.map(({ id, content }) => [id, plain(content)]),
  );
  return page.contents.map(({ heading: id, content, table }) => {
    const heading = id === undefined ? undefined : headings.get(id);
    const text = table === undefined ? plain(content) : row(content);
    const own = words(text);
    const block: Text = { weights: new Map(), length: own.length };
    count(block, own, 1);
    count(block, words(/^\*\*(.+?)\*\*/.exec(text)?.[1] ?? ""), subjectWeight);
    count(block, words(heading ?? ""), headingWeight);
    count(block, words(page.title), titleWeight);
    count(block, words(page.description ?? ""), descriptionWeight);
    count(whole, own, 1);
    whole.length += own.length;
    return {
      path:
        id === undefined ? page.url : `${page.url}/#${id}`.replace("//", "/"),
      page: page.title,
      heading,
      text,
      ...block,
      whole,
      quotes: [...text.matchAll(quoted)]
        .map(([, ...quotes]) => words(quotes.join(" ")).join(" "))
        .filter((quote) => quote.includes(" ") || quote.length >= 8),
      topic: topics.find(({ pages }) => page.url.startsWith(pages)),
    };
  });
}

/** The last row of a small table: what it is about, then the rest. */
function row(table: string): string {
  const cells = (table.trim().split("\n").at(-1) ?? "")
    .replace(/^\||\|$/g, "")
    .split(/(?<!\\)\|/)
    .map((cell) => plain(cell.replaceAll("\\|", "|")));
  const [subject = "", ...rest] = cells;
  return `**${subject.replaceAll("**", "")}**: ${rest.filter(Boolean).join(" · ")}`;
}

/** As one paragraph: the site breaks its lines where the source does. */
const plain = (text: string) => text.replace(/\s+/g, " ").trim();
