/** Fields that change by themselves: counters, sign-ins, and the runtime's version, which an upgrade raises. */
const VOLATILE = new Set(["version", "lastLoginAt", "runtime"]);

/** The fields that name an entry of a list, whichever a view has. */
const NAMES = ["id", "uuid", "clientId"] as const;

type Fields = Readonly<Record<string, unknown>>;

/**
 * Where [after] says something else than [before]. A field only one of them has does not count, since two releases'
 * views may differ in their fields; an entry of a list that is gone or new does.
 */
export function differences(
  before: unknown,
  after: unknown,
  at: string,
): readonly string[] {
  if (Array.isArray(before) && Array.isArray(after)) {
    const [old, now] = [byName(before), byName(after)];
    return [...new Set([...old.keys(), ...now.keys()])].flatMap((name) =>
      old.has(name) && now.has(name)
        ? differences(old.get(name), now.get(name), `${at}[${name}]`)
        : `${at}[${name}] is ${old.has(name) ? "gone" : "new"}`,
    );
  }
  if (isFields(before) && isFields(after)) {
    return Object.keys(before)
      .filter((field) => field in after && !VOLATILE.has(field))
      .flatMap((field) =>
        differences(before[field], after[field], `${at}.${field}`),
      );
  }
  return before === after
    ? []
    : [`${at} was ${JSON.stringify(before)}, now ${JSON.stringify(after)}`];
}

/** A list's entries by their name, so that its order does not matter; plain values keep their place. */
function byName(list: readonly unknown[]): ReadonlyMap<string, unknown> {
  return new Map(
    list.map((entry, index) => [nameOf(entry) ?? String(index), entry]),
  );
}

function nameOf(entry: unknown): string | undefined {
  if (!isFields(entry)) return undefined;
  const field = NAMES.find((name) => typeof entry[name] === "string");
  return field === undefined ? undefined : String(entry[field]);
}

function isFields(value: unknown): value is Fields {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}
