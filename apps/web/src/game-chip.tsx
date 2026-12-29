import type { TextSpanView } from "@ogcloud/api-client";
import { cn, GameText, gameLook } from "@ogcloud/ui";

/** In-game text drawn small on the game's dark backdrop, for tables. */
export function GameChip({
  spans,
  wraps = false,
}: {
  spans: readonly TextSpanView[];
  /** Where it stands in a narrow place, which a table's column never is. */
  wraps?: boolean;
}) {
  return (
    <span
      className={cn(
        "inline-block rounded-small px-1.5 py-0.5 font-game text-small game-selection",
        wraps ? "whitespace-pre-wrap" : "whitespace-pre",
      )}
      style={{ backgroundColor: gameLook.panel }}
    >
      <GameText spans={spans} defaultColour={gameLook.text} />
    </span>
  );
}
