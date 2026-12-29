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
// this one refuses what `Parser.kt` and `TextField.kt` there refuse, but for too many colours in the server list, so
// nobody learns a text their network would not take.

const COLOURS = new Map<string, string>(Object.entries(minecraftColours));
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
const PUNISHMENT = {
  name: "Steve",
  reason: "Cheating",
  id: "1042",
  moderator: "Alex",
};
const ENDING = { until: "2027-01-31 18:00", left: "6 days 23 hours" };
/** What each field's placeholders are filled with; a field that is not here has none. */
const PLACEHOLDERS: Partial<
  Record<TextPreviewRequestField, Readonly<Record<string, string>>>
> = {
  NAME_FORMAT: { name: "Steve" },
  TABLIST_HEADER: TABLIST,
  TABLIST_FOOTER: TABLIST,
  MUTE_MESSAGE: { ...PUNISHMENT, ...ENDING },
  PUNISHMENT_KICK_MESSAGE: PUNISHMENT,
  BAN_MESSAGE: { ...PUNISHMENT, ...ENDING },
  NPC_TITLE: NPC,
  NPC_SUBTITLE: NPC,
};

const MAX_LENGTH = 2_048;
/** What 1.8 leaves a rank's prefix: 16 characters, codes included, less the code of the name's colour (D-0204). */
const OLD_PREFIX_LENGTH = 14;
const CODE_LENGTH = 2;
const HEX = /^#[0-9a-f]{6}$/i;
const CONTROL = /[^\P{Cc}\n]/u;
const TOKEN =
  /\\[<{\\]|<(\/?)([^<>:]*)((?::[^<>:]*)*)>|\{([a-zA-Z][a-zA-Z0-9_]*)\}|./gsu;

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
  HEX.test(name) ? name.toUpperCase() : COLOURS.get(name.toLowerCase());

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
  (name) => COLOURS.get(name) ?? "#FFFFFF",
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
  return [...COLOURS.values()].reduce((best, candidate) =>
    distance(candidate) < distance(best) ? candidate : best,
  );
}

/** What a tag opens, or why it opens nothing. */
function opened(
  name: string,
  values: readonly string[],
): Open | TextErrorViewCode {
  if (name === "rainbow")
    return values.length > 0
      ? "TAG_ARGUMENTS"
      : { name, paint: { stops: RAINBOW, letters: 0 } };
  if (name === "gradient" || name === "color") {
    const stops = values.map(colourOf).filter((stop) => stop !== undefined);
    if (stops.length < values.length) return "BAD_COLOUR";
    if (name === "gradient" && stops.length < 2) return "GRADIENT_STOPS";
    if (name === "color" && stops.length !== 1) return "COLOUR_COUNT";
    return { name, paint: { stops, letters: 0 } };
  }
  if (values.length > 0) return "UNKNOWN_TAG";
  const style = STYLES.find((candidate) => candidate === name);
  if (style !== undefined) return { name, style };
  const colour = colourOf(name);
  return colour === undefined
    ? "UNKNOWN_TAG"
    : { name, paint: { stops: [colour], letters: 0 } };
}

const REASONS: Record<TextErrorViewCode, string> = {
  UNKNOWN_TAG: "There is no such tag",
  BAD_COLOUR: "This is no colour",
  GRADIENT_STOPS: "A gradient needs two colours or more",
  LONE_ANGLE: "This < begins no tag; write \\< for the character",
  UNMATCHED_CLOSE: "This closes nothing",
  UNKNOWN_PLACEHOLDER: "This text has no such placeholder",
  MISSING_PLACEHOLDER: "The name format needs {name}",
  COLOUR_COUNT: "This takes one colour",
  TAG_ARGUMENTS: "This takes nothing after its name",
  SECTION_SIGN: "§ is a legacy code; write tags instead",
  CONTROL_CHARACTER: "This character cannot be shown",
  TOO_LONG: `A text has at most ${MAX_LENGTH} characters`,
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

/** A rank's prefix as 1.8 has room for it, the codes for colours and styles counted. */
function cutPrefix(spans: readonly TextSpanView[]): TextSpanView[] {
  const kept: TextSpanView[] = [];
  let room = OLD_PREFIX_LENGTH;
  for (const span of spans) {
    const styles = STYLES.filter((style) => span[style]).length;
    const plain = kept.length === 0 && span.color == null && styles === 0;
    room -= plain ? 0 : (1 + styles) * CODE_LENGTH;
    if (room <= 0) break;
    kept.push({ ...span, text: span.text.slice(0, room) });
    room -= span.text.length;
  }
  return kept;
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
    errors.push({ code, offset, length, reason: REASONS[code] });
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

  if (text.length > MAX_LENGTH) {
    refuse("TOO_LONG", MAX_LENGTH, text.length - MAX_LENGTH);
    return { errors, rendering: null, placeholders };
  }
  const used = new Set<string>();
  for (const match of text.matchAll(TOKEN)) {
    const [token, closing, tag, rest = "", placeholder] = match;
    if (tag !== undefined) {
      const name = tag.toLowerCase();
      if (`${closing}${name}${rest}` === "reset") open = [];
      else if (closing === "/") {
        const at = open.findLastIndex(
          (candidate) =>
            rest === "" &&
            (candidate.name === name ||
              (name === "color" && candidate.paint?.stops.length === 1)),
        );
        if (at < 0) refuse("UNMATCHED_CLOSE", match.index, token.length);
        else open = open.slice(0, at);
      } else {
        const next = opened(name, rest.split(":").slice(1));
        if (typeof next === "string") refuse(next, match.index, token.length);
        else open = [...open, next];
      }
    } else if (placeholder !== undefined) {
      used.add(placeholder);
      if (placeholders.includes(placeholder)) write(filled[placeholder] ?? "");
      else refuse("UNKNOWN_PLACEHOLDER", match.index, token.length);
    } else if (token === "<") refuse("LONE_ANGLE", match.index, token.length);
    else if (token === "§") refuse("SECTION_SIGN", match.index, token.length);
    else if (CONTROL.test(token))
      refuse("CONTROL_CHARACTER", match.index, token.length);
    else
      write(
        token.length > 1 && token.startsWith("\\") ? token.slice(1) : token,
      );
  }
  if (field === "NAME_FORMAT" && text !== "" && !used.has("name"))
    refuse("MISSING_PLACEHOLDER", text.length, 0);
  if (errors.length > 0) return { errors, rendering: null, placeholders };

  const drawn = (colour: (paint: Paint, at: number) => string) =>
    joined(
      letters.map(({ text: letter, paint, at, styles }) => ({
        text: letter,
        color: paint === undefined ? null : colour(paint, at),
        bold: styles.has("bold"),
        italic: styles.has("italic"),
        underlined: styles.has("underlined"),
        strikethrough: styles.has("strikethrough"),
        obfuscated: styles.has("obfuscated"),
      })),
    );
  const modern = drawn(colourAt);
  const legacy =
    field === "TAB_PREFIX"
      ? cutPrefix(drawn((paint) => nearest(colourAt(paint, 0))))
      : drawn((paint, at) => nearest(colourAt(paint, at)));
  return { errors, rendering: { modern, legacy }, placeholders };
}
