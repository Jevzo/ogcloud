import { sizes } from "@ogcloud/tokens";
import {
  createColumnHelper,
  createSortedRowModel,
  metaHelper,
  type RowData,
  rowSortingFeature,
  sortFns,
  tableFeatures,
  useTable,
} from "@tanstack/react-table";
import { useVirtualizer } from "@tanstack/react-virtual";
import {
  ArrowDown,
  ArrowUp,
  Ellipsis,
  type LucideIcon,
  PanelRight,
  RotateCw,
  TriangleAlert,
} from "lucide-react";
import { type ReactNode, useMemo, useRef } from "react";
import { useTranslation } from "react-i18next";
import { cn } from "../lib/cn.ts";
import { Button } from "./button.tsx";
import { EmptyState } from "./layout.tsx";
import { Loading, useLoading, Value } from "./loading.tsx";
import { Menu, type MenuItem } from "./menu.tsx";

/** What a column may say about itself to the table. */
export interface ColumnMeta {
  /** Counts, sizes and ratios: right-aligned with tabular figures, head included (D-0231). */
  numeric?: boolean;
  /**
   * Free text, cut with dots and in full on hover, so a long one never pushes the state and the actions out of view:
   * `short` asks for no more than a fixed width, `rest` takes what the other columns leave, or its share of a wide table.
   */
  text?: "short" | "rest";
}

/** The features every OgCloud table registers: client-side sorting. */
export const tableFeatureSet = tableFeatures({
  rowSortingFeature,
  sortedRowModel: createSortedRowModel(),
  sortFns,
  columnMeta: metaHelper<ColumnMeta>(),
});

export const columnsFor = <T extends RowData>() =>
  createColumnHelper<typeof tableFeatureSet, T>();

export type Columns<T extends RowData> = ReturnType<
  ReturnType<typeof columnsFor<T>>["columns"]
>;

export interface RowAction {
  label: string;
  icon: LucideIcon;
  onPress: () => void;
}

export interface RowActions {
  /** The row's most frequent actions as icon buttons, shown on hover and keyboard focus (D-0210). */
  inline?: readonly RowAction[];
  /** Everything, in the ⋯ menu that every row shows. */
  menu: readonly (readonly MenuItem[])[];
}

// Long lists (players, servers at scale) render only the rows in view.
const VIRTUALIZE_FROM = 100;
const ESTIMATED_ROW_PX = sizes.rowHeight;
const OVERSCAN_ROWS = 8;
const LOADING_ROWS = 5;
// Actions stay in view while a wide table scrolls sideways beneath them.
const ACTIONS_CELL = "sticky right-0 border-border-subtle border-b px-2";
// Shown on hover and focus only, so they lie over the row's end instead of keeping room that its columns need.
const HOVER_ACTIONS =
  "absolute inset-y-0 right-full flex items-center gap-0.5 bg-linear-to-r from-transparent to-surface-2 to-20% pr-0.5 pl-5 opacity-0 transition-opacity group-focus-within:opacity-100 group-hover:opacity-100";
// The limits stand on the cell: text inside it asks for no more, and still fills a column that got wider.
const TEXT_CELL = {
  short: "max-w-60",
  rest: "w-full min-w-40 max-w-0 @table-wide/rows:w-2/5",
} as const;
// The head's band; each cell reaches one pixel into the next, so fractional column widths leave no seams.
const HEAD_CELL = "bg-surface-3 shadow-[1px_0_0_var(--og-surface-3)]";

/** Why a list could not load, and a way to try again; shown where the rows would be. */
export interface TableFailure {
  message: string;
  retry: () => void;
}

interface DataTableProps<T extends RowData> {
  label: string;
  data: readonly T[];
  columns: Columns<T>;
  getRowId: (row: T) => string;
  actions?: ((row: T) => RowActions) | undefined;
  loading?: boolean;
  /** A row as the contract shapes it, drawn as skeleton rows while the real ones load (D-0228). */
  placeholder: T;
  empty: ReactNode;
  /** More rows exist than are loaded: sorting these alone would mislead, so it is off. */
  partial?: boolean;
  /** Set while the rows failed to load; with rows already shown, they stay. */
  failure?: TableFailure | undefined;
  /** A long list that scrolls within its page: it shrinks to what the flex column around it has left. */
  fills?: boolean;
  /** Opens a row's drawer: a click on the row, or its details button for the keyboard (D-0231). */
  onRowOpen?: ((row: T) => void) | undefined;
}

// Clicks on the row's own links and buttons do what they say, not open the drawer.
const INTERACTIVE = "a, button, input, select, textarea, [role=menuitem]";

export function DataTable<T extends RowData>({
  label,
  data,
  columns,
  getRowId,
  actions,
  loading: loadingRows = false,
  placeholder,
  empty,
  partial = false,
  failure,
  fills = false,
  onRowOpen,
}: DataTableProps<T>) {
  const { t } = useTranslation("ui");
  // A loading view passes its own placeholder rows; a table loading alone draws a few of its placeholder.
  const loading = useLoading() || loadingRows;
  const placeholders = useMemo(
    () => Array.from({ length: LOADING_ROWS }, () => placeholder),
    [placeholder],
  );
  const table = useTable({
    features: tableFeatureSet,
    columns,
    data: (loadingRows ? placeholders : data) as T[],
    getRowId: (row, index) => (loading ? `loading-${index}` : getRowId(row)),
    enableSorting: !partial,
  });
  const scroller = useRef<HTMLDivElement>(null);
  const rows = table.getRowModel().rows;
  const virtual = rows.length >= VIRTUALIZE_FROM && fills;
  const virtualizer = useVirtualizer({
    count: virtual ? rows.length : 0,
    getScrollElement: () => scroller.current,
    estimateSize: () => ESTIMATED_ROW_PX,
    getItemKey: (index) => rows[index]?.id ?? index,
    overscan: OVERSCAN_ROWS,
  });
  const items = virtualizer.getVirtualItems();
  const visible = virtual
    ? items.flatMap((item) => rows[item.index] ?? [])
    : rows;
  const paddingTop = virtual ? (items[0]?.start ?? 0) : 0;
  const paddingBottom = virtual
    ? virtualizer.getTotalSize() - (items.at(-1)?.end ?? 0)
    : 0;
  const hasActions = actions !== undefined || onRowOpen !== undefined;
  const columnCount = table.getAllLeafColumns().length + (hasActions ? 1 : 0);

  return (
    <Loading when={loading}>
      <div
        ref={scroller}
        // Positioned, or what a cell hides for screen readers would lengthen the page instead of this box.
        className={cn(
          "@container/rows relative overflow-auto",
          fills && "min-h-0",
        )}
      >
        <table
          aria-label={label}
          className="w-full border-collapse text-table tabular-nums"
        >
          <thead className="sticky top-0 z-10">
            {table.getHeaderGroups().map((group) => (
              <tr key={group.id}>
                {group.headers.map((header) => {
                  const sorted =
                    header.column.getCanSort() && header.column.getIsSorted();
                  const numeric = header.column.columnDef.meta?.numeric;
                  return (
                    <th
                      key={header.id}
                      scope="col"
                      aria-sort={
                        sorted === "asc"
                          ? "ascending"
                          : sorted === "desc"
                            ? "descending"
                            : undefined
                      }
                      className={cn(
                        HEAD_CELL,
                        "h-row border-border-subtle border-b px-3 font-label text-text-3 whitespace-nowrap first:pl-4",
                        numeric ? "text-right" : "text-left",
                      )}
                    >
                      {header.isPlaceholder ? null : header.column.getCanSort() ? (
                        <button
                          type="button"
                          onClick={header.column.getToggleSortingHandler()}
                          className={cn(
                            "inline-flex min-h-6 cursor-pointer items-center gap-1 hover:text-text",
                            // A right-aligned head keeps its label on the column's edge and its arrow inside.
                            numeric && "flex-row-reverse",
                          )}
                        >
                          <table.FlexRender header={header} />
                          {sorted === "asc" ? (
                            <ArrowUp
                              aria-label={t("table.sortedAscending")}
                              size={13}
                            />
                          ) : sorted === "desc" ? (
                            <ArrowDown
                              aria-label={t("table.sortedDescending")}
                              size={13}
                            />
                          ) : null}
                        </button>
                      ) : (
                        <table.FlexRender header={header} />
                      )}
                    </th>
                  );
                })}
                {hasActions ? (
                  <th
                    scope="col"
                    className={cn(HEAD_CELL, ACTIONS_CELL, "w-px")}
                  >
                    <span className="sr-only">{t("table.actions")}</span>
                  </th>
                ) : null}
              </tr>
            ))}
          </thead>
          <tbody>
            {rows.length === 0 ? (
              <tr>
                <td colSpan={columnCount} className="p-4">
                  {failure === undefined ? (
                    empty
                  ) : (
                    <EmptyState
                      icon={TriangleAlert}
                      title={t("table.failed")}
                      description={failure.message}
                      action={
                        <Button icon={RotateCw} onClick={failure.retry}>
                          {t("table.retry")}
                        </Button>
                      }
                    />
                  )}
                </td>
              </tr>
            ) : (
              <>
                {paddingTop > 0 ? <tr style={{ height: paddingTop }} /> : null}
                {visible.map((row) => {
                  const rowActions = actions?.(row.original);
                  const open =
                    onRowOpen === undefined || loading
                      ? undefined
                      : () => onRowOpen(row.original);
                  return (
                    <tr
                      key={row.id}
                      data-index={virtual ? row.index : undefined}
                      ref={virtual ? virtualizer.measureElement : undefined}
                      onClick={
                        open === undefined
                          ? undefined
                          : (event) => {
                              // Clicks bubble here from portals too (a row's open ⋯ menu), and a drag selects text.
                              if (
                                event.target instanceof Element &&
                                event.currentTarget.contains(event.target) &&
                                event.target.closest(INTERACTIVE) === null &&
                                (window.getSelection()?.toString() ?? "") === ""
                              ) {
                                open();
                              }
                            }
                      }
                      className={cn(
                        "group hover:bg-surface-2 focus-within:bg-surface-2",
                        open !== undefined && "cursor-pointer",
                      )}
                    >
                      {row.getAllCells().map((cell) => {
                        const { numeric, text } =
                          cell.column.columnDef.meta ?? {};
                        const content = <table.FlexRender cell={cell} />;
                        return (
                          // One line per row, so rows keep their height and the virtualiser's measure.
                          <td
                            key={cell.id}
                            className={cn(
                              "h-row border-border-subtle border-b px-3 whitespace-nowrap first:pl-4",
                              numeric && "text-right",
                              text !== undefined && TEXT_CELL[text],
                            )}
                          >
                            {loading ? (
                              <Value className="align-middle">{content}</Value>
                            ) : text === undefined ? (
                              content
                            ) : (
                              <span
                                title={String(cell.getValue() ?? "")}
                                // The padding keeps the focus ring of a link inside whole.
                                className="-mx-1 block truncate px-1"
                              >
                                {content}
                              </span>
                            )}
                          </td>
                        );
                      })}
                      {hasActions ? (
                        <td
                          className={cn(
                            ACTIONS_CELL,
                            "bg-surface text-right whitespace-nowrap group-focus-within:bg-surface-2 group-hover:bg-surface-2",
                          )}
                        >
                          <span className="relative inline-flex h-button-sm items-center align-middle">
                            <span className={HOVER_ACTIONS}>
                              {open === undefined ? null : (
                                <Button
                                  kind="ghost"
                                  size="sm"
                                  icon={PanelRight}
                                  iconOnly
                                  onClick={open}
                                >
                                  {t("table.details")}
                                </Button>
                              )}
                              {rowActions?.inline?.map((action) => (
                                <Button
                                  key={action.label}
                                  kind="ghost"
                                  size="sm"
                                  icon={action.icon}
                                  iconOnly
                                  onClick={action.onPress}
                                >
                                  {action.label}
                                </Button>
                              ))}
                            </span>
                            {rowActions === undefined ? null : (
                              <Menu
                                groups={rowActions.menu}
                                trigger={
                                  <Button
                                    kind="ghost"
                                    size="sm"
                                    icon={Ellipsis}
                                    iconOnly
                                  >
                                    {t("actions.more")}
                                  </Button>
                                }
                              />
                            )}
                          </span>
                        </td>
                      ) : null}
                    </tr>
                  );
                })}
                {paddingBottom > 0 ? (
                  <tr style={{ height: paddingBottom }} />
                ) : null}
              </>
            )}
          </tbody>
        </table>
      </div>
    </Loading>
  );
}
