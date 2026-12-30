import type { columnsFor } from "@ogcloud/ui";
import { ActorName } from "./actor.tsx";
import { Ago } from "./ago.tsx";
import { Mono } from "./details.tsx";
import { GroupLink } from "./links.tsx";
import { Load } from "./load.tsx";
import { type Place, placeOf } from "./place.ts";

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

/** A sortable column of ids and machine names, in the mono face. */
export function monoColumn<T extends object>(
  columns: Columns<T>,
  id: string,
  header: string,
  value: (row: T) => string,
) {
  return columns.accessor(value, {
    id,
    header: () => header,
    cell: (cell) => <Mono className="text-text-2">{cell.getValue()}</Mono>,
  });
}

/** The group a record belongs to, which leads there. */
export function groupColumn<T extends object>(
  columns: Columns<T>,
  header: string,
  groupOf: (row: T) => string,
) {
  return columns.accessor(groupOf, {
    id: "group",
    header: () => header,
    meta: { text: "short" },
    cell: (cell) => <GroupLink id={cell.getValue()} />,
  });
}

/** How many players are there, of those who fit. */
export function playersColumn<T extends { players: number }>(
  columns: Columns<T>,
  header: string,
  roomOf: (row: T) => number,
) {
  return columns.accessor((row) => row.players, {
    id: "players",
    header: () => header,
    meta: { numeric: true },
    cell: (cell) => (
      <Load value={cell.getValue()} max={roomOf(cell.row.original)} />
    ),
  });
}

/** Where a record stands in its world, which has no order to sort by. */
export function placeColumn<T extends object>(
  columns: Columns<T>,
  header: string,
  at: (row: T) => Place,
) {
  return columns.accessor((row) => placeOf(at(row)), {
    id: "place",
    header: () => header,
    enableSorting: false,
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
