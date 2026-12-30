import type { columnsFor } from "@ogcloud/ui";
import { ActorName } from "./actor.tsx";
import { Ago } from "./ago.tsx";
import { Mono } from "./details.tsx";

type Columns<T extends object> = ReturnType<typeof columnsFor<T>>;

/** A sortable column of moments, shown as how long ago they were. */
export function agoColumn<T extends object>(
  columns: Columns<T>,
  id: string,
  header: string,
  at: (row: T) => string | null | undefined,
) {
  return columns.accessor(at, {
    id,
    header: () => header,
    cell: (cell) => <Ago at={cell.getValue()} />,
  });
}

/** A sortable column of ids and machine names, in the mono face; [truncated] for long ones, such as a UUID. */
export function monoColumn<T extends object>(
  columns: Columns<T>,
  id: string,
  header: string,
  value: (row: T) => string,
  truncated = false,
) {
  return columns.accessor(value, {
    id,
    header: () => header,
    ...(truncated ? { meta: { text: "short" } } : {}),
    cell: (cell) => <Mono className="text-text-2">{cell.getValue()}</Mono>,
  });
}

/** Who did it, by name (D-0379). */
export function actorColumn<T extends object>(
  columns: Columns<T>,
  id: string,
  header: string,
  actor: (row: T) => string,
) {
  return columns.accessor(actor, {
    id,
    header: () => header,
    meta: { text: "short" },
    cell: (cell) => (
      <span className="text-text-2">
        <ActorName actor={cell.getValue()} />
      </span>
    ),
  });
}
