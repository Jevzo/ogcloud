import type {
  TextErrorView,
  TextErrorViewCode,
  TextPreview,
  TextPreviewRequest,
  TextPreviewRequestField,
  TextSpanView,
} from "@ogcloud/api-client";
import { minecraftColours } from "@ogcloud/ui";

// Stands in for the API's text preview in the screenshots and the demo. The one real parser is contracts/text (D-0202);
// this one follows docs/site/content/plugins/texts.mdx as far as a picture needs it.

const COLOURS: Readonly<Record<string, string>> = minecraftColours;
const STYLES = [
  "bold",
  "italic",
  "underlined",
  "strikethrough",
  "obfuscated",
] as const;
type Style = (typeof STYLES)[number];

const TABLIST = {
  onlinePlayers: "1,284",
  maxPlayers: "5,000",
  server: "lobby-3fbab4",
  group: "lobby",
  proxy: "proxy-3fa9c1",
  ping: "24",
  permissionGroup: "Player",
};
const NPC = { players: "828", servers: "14" };
/** What each field's placeholders are filled with; a field that is not here has none. */
const PLACEHOLDERS: Partial<
  Record<TextPreviewRequestField, Readonly<Record<string, string>>>
> = {
  NAME_FORMAT: { name: "Steve" },
  TABLIST_HEADER: TABLIST,
  TABLIST_FOOTER: TABLIST,
  NPC_TITLE: NPC,
  NPC_SUBTITLE: NPC,
};

const HEX = /^#[0-9a-f]{6}$/i;
const TOKEN = /\\[<{\\]|<(\/?)([^<>:]*)((?::[^<>:]*)*)>|\{([a-zA-Z]+)\}|./gsu;

/** Letters that share their colours: one colour, or stops spread over however many there are in the end. */
interface Paint {
  readonly stops: readonly string[];
  letters: number;
}
interface Open {
  readonly name: string;
  readonly paint?: Paint | undefined;
  readonly style?: Style | undefined;
}
interface Letter {
  readonly text: string;
  readonly paint: Paint | undefined;
  readonly at: number;
  readonly styles: ReadonlySet<Style>;
}

const colourOf = (name: string): string | undefined =>
  HEX.test(name) ? name.toUpperCase() : COLOURS[name.toLowerCase()];

const channels = (colour: string) =>
  [1, 3, 5].map((start) => Number.parseInt(colour.slice(start, start + 2), 16));

function mix(from: string, to: string, share: number): string {
  const end = channels(to);
  const mixed = channels(from).map((value, index) =>
    Math.round(value + ((end[index] ?? value) - value) * share),
  );
  return `#${mixed.map((value) => value.toString(16).padStart(2, "0")).join("")}`.toUpperCase();
}

const RAINBOW = ["red", "yellow", "green", "aqua", "blue", "light_purple"].map(
  (name) => COLOURS[name] ?? "#FFFFFF",
);

function colourAt({ stops, letters }: Paint, at: number): string {
  const place = letters < 2 ? 0 : (at / (letters - 1)) * (stops.length - 1);
  const index = Math.min(Math.floor(place), stops.length - 2);
  const from = stops[Math.max(index, 0)] ?? "#FFFFFF";
  return mix(from, stops[index + 1] ?? from, place - Math.max(index, 0));
}

/** The named colour an older client sees in its place. */
function nearest(colour: string): string {
  const wanted = channels(colour);
  const distance = (candidate: string) =>
    channels(candidate).reduce(
      (sum, value, index) => sum + (value - (wanted[index] ?? 0)) ** 2,
      0,
    );
  return Object.values(COLOURS).reduce((best, candidate) =>
    distance(candidate) < distance(best) ? candidate : best,
  );
}

/** What a tag opens, or why it opens nothing. */
function opened(
  name: string,
  values: readonly string[],
): Open | TextErrorViewCode {
  const style = STYLES.find((candidate) => candidate === name);
  if (style !== undefined) return { name, style };
  if (name === "rainbow")
    return { name, paint: { stops: RAINBOW, letters: 0 } };
  const stops = values.map(colourOf);
  const known = stops.filter((stop) => stop !== undefined);
  if (name === "gradient") {
    if (known.length < stops.length) return "BAD_COLOUR";
    return known.length < 2
      ? "GRADIENT_STOPS"
      : { name, paint: { stops: known, letters: 0 } };
  }
  const colour = name === "color" ? known[0] : colourOf(name);
  if (colour !== undefined)
    return { name, paint: { stops: [colour], letters: 0 } };
  return name === "color" || name.startsWith("#")
    ? "BAD_COLOUR"
    : "UNKNOWN_TAG";
}

const REASONS: Partial<Record<TextErrorViewCode, string>> = {
  UNKNOWN_TAG: "There is no such tag",
  BAD_COLOUR: "This is no colour",
  GRADIENT_STOPS: "A gradient needs two colours or more",
  LONE_ANGLE: "This < begins no tag; write \\< for the character",
  UNMATCHED_CLOSE: "This closes nothing",
  UNKNOWN_PLACEHOLDER: "This text has no such placeholder",
  MISSING_PLACEHOLDER: "The name format needs {name}",
};

const sameLook = (a: TextSpanView, b: TextSpanView) =>
  a.color === b.color && STYLES.every((style) => a[style] === b[style]);

function joined(spans: readonly TextSpanView[]): TextSpanView[] {
  const result: TextSpanView[] = [];
  for (const span of spans) {
    const last = result.at(-1);
    if (last !== undefined && sameLook(last, span)) last.text += span.text;
    else result.push({ ...span });
  }
  return result;
}

export function previewOf({
  text,
  field,
  values = {},
}: TextPreviewRequest): TextPreview {
  const filled = { ...PLACEHOLDERS[field], ...values };
  const placeholders = Object.keys(PLACEHOLDERS[field] ?? {});
  const errors: TextErrorView[] = [];
  const letters: Letter[] = [];
  let open: Open[] = [];
  const refuse = (code: TextErrorViewCode, offset: number, length: number) =>
    errors.push({ code, offset, length, reason: REASONS[code] ?? code });
  const write = (written: string) => {
    const paint = open.findLast((tag) => tag.paint !== undefined)?.paint;
    const styles = new Set(open.flatMap(({ style }) => style ?? []));
    // One colour needs no letter of its own.
    for (const letter of paint === undefined || paint.stops.length < 2
      ? [written]
      : written) {
      letters.push({ text: letter, paint, at: paint?.letters ?? 0, styles });
      if (paint !== undefined) paint.letters += 1;
    }
  };

  for (const match of text.matchAll(TOKEN)) {
    const [token, closing, tag, rest = "", placeholder] = match;
    if (tag !== undefined) {
      const name = tag.toLowerCase();
      if (name === "reset") open = [];
      else if (closing === "/") {
        const at = open.findLastIndex(
          (candidate) =>
            candidate.name === name ||
            (name === "color" && candidate.paint?.stops.length === 1),
        );
        if (at < 0) refuse("UNMATCHED_CLOSE", match.index, token.length);
        else open = open.slice(0, at);
      } else {
        const next = opened(name, rest.split(":").slice(1));
        if (typeof next === "string") refuse(next, match.index, token.length);
        else open = [...open, next];
      }
    } else if (placeholder !== undefined) {
      const value = filled[placeholder];
      if (value !== undefined) write(value);
      else if (placeholders.length > 0)
        refuse("UNKNOWN_PLACEHOLDER", match.index, token.length);
      else write(token);
    } else if (token === "<") refuse("LONE_ANGLE", match.index, token.length);
    else
      write(
        token.length > 1 && token.startsWith("\\") ? token.slice(1) : token,
      );
  }
  if (field === "NAME_FORMAT" && !text.includes("{name}"))
    refuse("MISSING_PLACEHOLDER", 0, text.length);
  if (errors.length > 0) return { errors, rendering: null, placeholders };

  const modern = joined(
    letters.map(({ text: letter, paint, at, styles }) => ({
      text: letter,
      color: paint === undefined ? null : colourAt(paint, at),
      bold: styles.has("bold"),
      italic: styles.has("italic"),
      underlined: styles.has("underlined"),
      strikethrough: styles.has("strikethrough"),
      obfuscated: styles.has("obfuscated"),
    })),
  );
  const legacy = joined(
    modern.map((span) => ({
      ...span,
      color: span.color == null ? null : nearest(span.color),
    })),
  );
  return { errors, rendering: { modern, legacy }, placeholders };
}
