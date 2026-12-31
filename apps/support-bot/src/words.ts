/** What a sentence needs and a search does not. */
const fillers = new Set(
  `a about after all also always an and any anybody anyone are as at be been before but by can cant cannot could did do does
  doesnt dont ever every for from gave get gets getting give go gone got had has have hello help hey hi how i if im in is
  isnt it its just keep keeps know like make many may me mean much my need never no not now of ogcloud on only or our
  please should so some somebody someone something still that the their them then there these they thing this to try trying
  us use using want was we were what when where which while who whole why will with wont work working works would you your`
    .trim()
    .split(/\s+/),
);

/** What people call by another word than the docs do. */
const synonyms = new Map(
  Object.entries({
    authenticator: "factor",
    cert: "certificate",
    config: "setting",
    configuration: "setting",
    db: "database",
    https: "certificate",
    laggy: "lag",
    login: "sign",
    logo: "icon",
    mc: "minecraft",
    mfa: "factor",
    migrate: "move",
    migration: "move",
    op: "rank",
    operator: "rank",
    panel: "dashboard",
    perm: "permission",
    postgres: "database",
    postgresql: "database",
    pw: "password",
    ram: "memory",
    ssl: "certificate",
    tls: "certificate",
    totp: "factor",
    unban: "lift",
    uninstall: "delete",
    update: "upgrade",
    updating: "upgrade",
    velocity: "proxy",
    vps: "machine",
    website: "dashboard",
  }).map(([word, by]) => [stem(word), stem(by)]),
);

/** The words of [text] in the form they are compared in: small, without fillers and without their endings. */
export function words(text: string): string[] {
  return (text.match(/[\p{L}\p{N}]+(?:['’][\p{L}]+)?/gu) ?? [])
    .map((word) => word.replace(/['’]/g, ""))
    .filter((word) => !isFiller(word))
    .flatMap((word) => word.split(partsOfName))
    .filter((word) => !isFiller(word))
    .map((word) => stem(word.toLowerCase()))
    .map((word) => synonyms.get(word) ?? word);
}

const isFiller = (word: string) =>
  fillers.has(word.toLowerCase()) || fillers.has(stem(word.toLowerCase()));

/** Between the words of a name such as ImagePullBackOff or OOMKilled. */
const partsOfName = /(?<=[\p{Ll}\p{N}])(?=\p{Lu})|(?<=\p{Lu})(?=\p{Lu}\p{Ll})/u;

/** Enough of English to find "crashes" by "crashed": both become "crash". */
function stem(word: string): string {
  if (word.length < 5) return word.length > 3 ? word.replace(/s$/, "") : word;
  return word
    .replace(/(?:ies|ied)$/, "y")
    .replace(/(?<=[^aeiou]{2}|[aeiou][^aeiou])(?:ing|ed)$/, "")
    .replace(/(?<=ss|sh|ch|x)es$/, "")
    .replace(/(?<!s)s$/, "")
    .replace(/(?<=[a-z]{3})e$/, "");
}

/** A log rather than a question: several lines, or one so long that nobody typed it. */
const isLog = (text: string) =>
  text.trim().includes("\n") || text.length > longQuestion;
const longQuestion = 300;
const maxLines = 12;
/** So that no pasted line can keep the expressions below busy. */
const maxLineLength = 500;

const severe =
  /error|exception|fail|fatal|panic|refus|denied|forbidden|cannot|can't|could not|unable|kill/i;
const telling =
  /warn|not found|no such|missing|invalid|unauthori[sz]ed|time[ds]? ?out|back ?off|insufficient|exceeded|reset|unavailable|unsupported|full|lost/i;

/** What says nothing about a problem: colours, times, addresses, ids, and the packages of a class. */
const noise: [RegExp, string][] = [
  // biome-ignore lint/suspicious/noControlCharactersInRegex: a terminal's colours start with one
  [/\u001b\[[0-9;]*m/g, ""],
  [/\d{4}-\d\d-\d\d[T ]\d\d:\d\d:\d\d\S*/g, " "],
  [/\[?\b\d{1,2}:\d\d(?::\d\d)?(?:[.,]\d+)?\b\]?/g, " "],
  [/\b\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?\b/g, " "],
  [/\b(?=[0-9a-f-]*\d)[0-9a-f]{6,}(?:-[0-9a-f]+)*\b/gi, " "],
  [/\b[a-z]+(?:\.[a-z_0-9]+){2,}\.(?=[A-Z])/g, " "],
];

/** Of a pasted log, the lines that tell what is wrong, the worst ones first; a question as it is. */
export function tellingPart(text: string): string {
  if (!isLog(text)) return clean(text);
  const lines = text
    // What is typed into a command loses its line breaks, so a time after a sentence starts a line as well.
    .split(/\n|(?<=[.!?]) (?=\[?\d{1,4}[:-])/)
    .filter((line) => line.trim() && !/^\s*(?:at |\.\.\. \d+ more)/.test(line))
    .map((line) => line.slice(0, maxLineLength));
  const problems = [
    ...lines.filter((line) => severe.test(line)),
    ...lines.filter((line) => !severe.test(line) && telling.test(line)),
  ];
  const kept = new Set<string>();
  for (const line of problems.length > 0 ? problems : lines) {
    if (kept.size === maxLines) break;
    kept.add(clean(line));
  }
  return [...kept].join("\n");
}

const clean = (line: string) =>
  noise
    .reduce((left, [pattern, by]) => left.replace(pattern, by), line)
    .replace(/\s+/g, " ")
    .trim();
