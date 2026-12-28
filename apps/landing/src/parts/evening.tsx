import type { CSSProperties } from "react";
import { useTranslation } from "react-i18next";
import { evening } from "../network/evening.ts";
import type { GroupId } from "../network/network.ts";

const GROUPS: readonly GroupId[] = ["survival", "lobby", "bedwars"];
/** What happens in five of the columns. The catalog names their times: 6 pm and a quarter of an hour for each column. */
const MOMENTS = [
  { id: "quiet", column: 0 },
  { id: "filling", column: 7 },
  { id: "crash", column: 15 },
  { id: "map", column: 22 },
  { id: "night", column: 30 },
] as const;
const CRASH = MOMENTS[2].column;

const columns = evening();
/** Each text is as wide as the drawing up to the next moment, so it begins right below its own column. */
const TEXT_WIDTHS = MOMENTS.map(({ column }, index) => {
  const next = MOMENTS[index + 1]?.column ?? columns.length;
  return `minmax(0, ${next - column}fr)`;
}).join(" ");
const total = ({ servers }: (typeof columns)[number]) =>
  GROUPS.reduce((sum, group) => sum + servers[group], 0);
const most = Math.max(...columns.map(total));

/** An evening's servers as columns of blocks, and what happens in five of them. */
export function Evening() {
  const { t } = useTranslation("landing");
  return (
    <section className="wide part">
      <h2 className="text-section">{t("evening.title")}</h2>
      <p className="mt-3 max-w-prose text-text-2">{t("evening.lead")}</p>
      <ul className="mt-4 flex flex-wrap gap-x-6 gap-y-1 text-note text-text-2">
        {GROUPS.map((group) => (
          <li key={group} className="flex items-center gap-2">
            <span className={`evening-key evening-${group}`} />
            {t(`evening.legend.${group}`)}
          </li>
        ))}
      </ul>
      <Blocks label={t("evening.picture", { most })} />
      <ol
        className="mt-3 grid gap-y-7 lg:grid-cols-(--texts)"
        style={{ "--texts": TEXT_WIDTHS } as CSSProperties}
      >
        {MOMENTS.map(({ id }) => (
          <li key={id} className="lg:pr-8">
            <h3 className="mb-1 text-subhead font-bold">
              {t(`evening.moments.${id}.time`)}
            </h3>
            <p className="max-w-prose text-text-2">
              {t(`evening.moments.${id}.text`)}
            </p>
          </li>
        ))}
      </ol>
    </section>
  );
}

/** A server on the drawing: twice as wide as it is high. */
const CELL = 24;
const ROW = 12;
const GAP = 2.5;
const AXIS = 8;

function Blocks({ label }: { label: string }) {
  const width = columns.length * CELL;
  const height = most * ROW;
  return (
    <svg
      role="img"
      aria-label={label}
      viewBox={`0 0 ${width} ${height + AXIS}`}
      className="mt-4 w-full"
    >
      {columns.map((column, index) => {
        const groups = GROUPS.flatMap((group) =>
          Array.from({ length: column.servers[group] }, () => group),
        );
        return groups.map((group, row) => (
          <rect
            key={`${column.minute}/${row}`}
            x={index * CELL + GAP / 2}
            y={height - (row + 1) * ROW + GAP / 2}
            width={CELL - GAP}
            height={ROW - GAP}
            className={
              index === CRASH && row === groups.length - 2
                ? "evening-crashed"
                : `evening-${group}`
            }
          />
        ));
      })}
      <path d={`M0 ${height + 2}H${width}`} className="evening-axis" />
      {MOMENTS.map(({ id, column }) => (
        <path
          key={id}
          d={`M${column * CELL + GAP / 2} ${height + 4}h${CELL - GAP}`}
          className="evening-mark"
        />
      ))}
    </svg>
  );
}
