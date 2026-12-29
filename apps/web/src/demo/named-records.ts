import { gone, taken } from "./refusal.ts";

interface NamedRecord<S extends { name: string }> {
  id: string;
  settings: S;
  version: number;
}

/** What the team keeps under names that are given once, whatever their case: punishment templates, chat rules. */
export class NamedRecords<S extends { name: string }> {
  readonly #what: string;
  readonly #newId: () => string;
  #records: NamedRecord<S>[];

  constructor(
    what: string,
    first: readonly NamedRecord<S>[],
    newId: () => string,
  ) {
    this.#what = what;
    this.#newId = newId;
    this.#records = structuredClone([...first]);
  }

  list = (): NamedRecord<S>[] =>
    this.#records.toSorted((a, b) =>
      a.settings.name.localeCompare(b.settings.name),
    );

  get(id: string): NamedRecord<S> {
    return (
      this.#records.find((record) => record.id === id) ??
      gone(this.#what.toLowerCase())
    );
  }

  create(settings: S): NamedRecord<S> {
    this.#checkName(settings);
    const record = { id: this.#newId(), settings, version: 0 };
    this.#records.push(record);
    return record;
  }

  update(id: string, settings: S): NamedRecord<S> {
    const { version } = this.get(id);
    this.#checkName(settings, id);
    const changed = { id, settings, version: version + 1 };
    this.#records = this.#records.map((record) =>
      record.id === id ? changed : record,
    );
    return changed;
  }

  delete(id: string): void {
    this.get(id);
    this.#records = this.#records.filter((record) => record.id !== id);
  }

  #checkName({ name }: S, own?: string): void {
    const wanted = name.toLowerCase();
    if (
      this.#records.some(
        ({ id, settings }) =>
          id !== own && settings.name.toLowerCase() === wanted,
      )
    )
      taken(this.#what, name);
  }
}
