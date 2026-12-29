import type { PortalPlaceView } from "@ogcloud/api-client";
import { gameLook, PortalShape } from "@ogcloud/ui";
import { useTranslation } from "react-i18next";

const BLOCK = "#";

const lookOf = ({ kind }: PortalPlaceView) =>
  kind === "END" ? "end" : "nether";

/** How many blocks a portal has. */
export const blocksOf = ({ rows }: PortalPlaceView): number =>
  rows.reduce((sum, row) => sum + row.split(BLOCK).length - 1, 0);

/** Where a portal is: its world, then the lowest x, y and z it reaches. */
export const placeOf = ({ world, x, y, z }: PortalPlaceView): string =>
  `${world} ${x} ${y} ${z}`;

/** A portal's shape drawn small, beside its name in tables. */
export function PortalThumb({ place }: { place: PortalPlaceView }) {
  return (
    <span
      data-skeleton=""
      className="inline-flex size-7 shrink-0 rounded-small p-1"
      style={{ backgroundColor: gameLook.panel }}
    >
      <PortalShape look={lookOf(place)} rows={place.rows} className="size-5" />
    </span>
  );
}

/** A portal's shape in the size its card allows. */
export function PortalPreview({ place }: { place: PortalPlaceView }) {
  const { t } = useTranslation("web");
  return (
    <div
      role="img"
      aria-label={t(`portals.shape.kind.${place.kind}`)}
      data-skeleton=""
      className="rounded-game p-4"
      style={{ backgroundColor: gameLook.panel }}
    >
      <PortalShape
        look={lookOf(place)}
        rows={place.rows}
        className="h-56 w-full"
      />
    </div>
  );
}
