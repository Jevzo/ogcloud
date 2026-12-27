import { useTranslation } from "react-i18next";
import { evening } from "../network/evening.ts";
import type { GroupId } from "../network/network.ts";

const GROUPS: readonly GroupId[] = ["survival", "lobby", "bedwars"];
const MOMENTS = [
  { id: "quiet", minute: 0 },
  { id: "filling", minute: 100 },
  { id: "crash", minute: 175 },
  { id: "map", minute: 250 },
  { id: "night", minute: 480 },
] as const;

const columns = evening();
const last = columns.at(-1)?.minute ?? 0;
const total = ({ servers }: (typeof columns)[number]) =>
  GROUPS.reduce((sum, group) => sum + servers[group], 0);
const most = Math.max(...columns.map(total));

/** An evening's servers as columns of blocks, and what happens at five of its minutes. */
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
      <ol className="mt-8 grid gap-x-8 gap-y-7 lg:grid-cols-5">
        {MOMENTS.map(({ id }) => (
          <li key={id}>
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
const AXIS = 14;
const CRASH = MOMENTS[2].minute;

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
        // The column closest to the crash shows the server that is gone.
        const crashes = Math.abs(column.minute - CRASH) < 7;
        return groups.map((group, row) => (
          <rect
            key={`${column.minute}/${row}`}
            x={index * CELL + GAP / 2}
            y={height - (row + 1) * ROW + GAP / 2}
            width={CELL - GAP}
            height={ROW - GAP}
            className={
              crashes && row === groups.length - 2
                ? "evening-crashed"
                : `evening-${group}`
            }
          />
        ));
      })}
      <path d={`M0 ${height + 2}H${width}`} className="evening-axis" />
      {MOMENTS.map(({ id, minute }) => (
        <path
          key={id}
          d={`M${(minute / last) * (width - CELL) + CELL / 2} ${height + 2}v${AXIS - 3}`}
          className="evening-tick"
        />
      ))}
    </svg>
  );
}
