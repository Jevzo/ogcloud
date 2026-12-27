import {
  type CSSProperties,
  type RefObject,
  useLayoutEffect,
  useRef,
} from "react";
import { useTranslation } from "react-i18next";
import {
  ISLAND_SIZE,
  origin,
  PROXY_SLOT,
  standing,
} from "../network/geometry.ts";
import {
  type Network,
  playersOn,
  type Rules,
  type Server,
} from "../network/network.ts";
import { Figure } from "./figure.tsx";
import { Island } from "./island.tsx";
import { PORTAL_DEPTH, Portal } from "./portal.tsx";
import { depth, ISLAND_HEIGHT, project, VIEW } from "./projection.ts";
import { Tree } from "./tree.tsx";

interface DioramaProps {
  network: Network;
  rules: Rules;
  still: boolean;
  paused: boolean;
  now: () => number;
  onCrash: (server: number) => void;
}

/** The network as islands on which its players stand; every server's name is the button that crashes it. */
export function Diorama(props: DioramaProps) {
  const { network, rules, still, paused, now, onCrash } = props;
  const drawing = useRef<SVGSVGElement>(null);
  usePaused(drawing, paused);
  const labels = useKeptFocus(network.servers);
  const servers = network.servers.toSorted(
    (one, other) => depth(origin(one.slot)) - depth(origin(other.slot)),
  );
  const isWalking = ({ trip }: Network["players"][number]) =>
    trip !== null && network.time < trip.arrives;
  const trees = servers
    .filter(({ state }) => state === "running")
    .flatMap(({ group, slot }) =>
      rules.blocked[group].map((tile) => {
        const place = { slot, tile };
        return {
          key: `tree-${slot}-${tile}`,
          walking: false,
          depth: depth(standing(place)),
          drawing: <Tree {...place} />,
        };
      }),
    );
  const figures = network.players.map((player) => ({
    key: `player-${player.id}`,
    walking: isWalking(player) || player.isThorsten,
    // A name tag is covered by nobody.
    depth: player.isThorsten
      ? Number.POSITIVE_INFINITY
      : depth(standing(player.place)),
    drawing: (
      <Figure
        player={player}
        walking={isWalking(player)}
        now={now}
        still={still}
      />
    ),
  }));
  // Whoever walks is drawn over those who stand.
  const portal = {
    key: "portal",
    walking: false,
    depth: PORTAL_DEPTH,
    drawing: <Portal />,
  };
  const standingFirst = [portal, ...trees, ...figures].sort(
    (one, other) =>
      Number(one.walking) - Number(other.walking) || one.depth - other.depth,
  );

  return (
    <div className="diorama" ref={labels.ref}>
      <svg
        ref={drawing}
        viewBox={`${VIEW.left} ${VIEW.top} ${VIEW.width} ${VIEW.height}`}
        aria-hidden="true"
      >
        <Island slot={PROXY_SLOT} kind="proxy" state="running" />
        {servers.map(({ id, group, slot, state }) => (
          <Island key={id} slot={slot} kind={group} state={state} />
        ))}
        {standingFirst.map(({ key, drawing }) => (
          <g key={key}>{drawing}</g>
        ))}
      </svg>
      <ProxyLabel />
      {servers.map((server) => (
        <ServerLabel
          key={server.slot}
          server={server}
          players={playersOn(network, server.id)}
          most={rules.scaling[server.group].playersPerServer}
          onCrash={onCrash}
          onFocus={labels.onFocus}
        />
      ))}
    </div>
  );
}

/** Holds every movement in the drawing where it is. */
function usePaused(drawing: RefObject<SVGSVGElement | null>, paused: boolean) {
  useLayoutEffect(() => {
    const [from, change] = paused
      ? (["running", "pause"] as const)
      : (["paused", "play"] as const);
    for (const animation of drawing.current?.getAnimations({ subtree: true }) ??
      [])
      if (animation.playState === from) animation[change]();
  }, [drawing, paused]);
}

/** Hands the keyboard's focus to another server, of the same group if there is one, once the one it was on is gone. */
function useKeptFocus(servers: readonly Server[]) {
  const ref = useRef<HTMLDivElement>(null);
  const focused = useRef<Server | null>(null);
  useLayoutEffect(() => {
    const last = focused.current;
    if (!last || servers.some(({ slot }) => slot === last.slot)) return;
    const next =
      servers.find(({ group }) => group === last.group) ?? servers[0];
    ref.current
      ?.querySelector<HTMLElement>(`[data-slot="${next?.slot}"]`)
      ?.focus({ preventScroll: true });
  }, [servers]);
  return {
    ref,
    onFocus: (server: Server | null) => {
      focused.current = server;
    },
  };
}

/** Blocks above an island at which its name floats. */
const LABEL_HEIGHT = 2.6;

/** The box around an island and its name, in shares of the drawing. */
function around(slot: number): CSSProperties {
  const { x, y } = origin(slot);
  const top = project({ x, y }, ISLAND_HEIGHT + LABEL_HEIGHT).y;
  const bottom = project({ x: x + ISLAND_SIZE, y: y + ISLAND_SIZE }).y;
  const left = project({ x, y: y + ISLAND_SIZE }).x;
  const right = project({ x: x + ISLAND_SIZE, y }).x;
  const share = (value: number, of: number) => `${(value / of) * 100}%`;
  return {
    left: share(left - VIEW.left, VIEW.width),
    top: share(top - VIEW.top, VIEW.height),
    width: share(right - left, VIEW.width),
    height: share(bottom - top, VIEW.height),
  };
}

function ProxyLabel() {
  const { t } = useTranslation("landing");
  return (
    <span className="site" style={around(PROXY_SLOT)}>
      <span className="tag">{t("network.proxy")}</span>
    </span>
  );
}

interface ServerLabelProps {
  server: Server;
  players: number;
  most: number;
  onCrash: (server: number) => void;
  onFocus: (server: Server | null) => void;
}

function ServerLabel(props: ServerLabelProps) {
  const { server, players, most, onCrash, onFocus } = props;
  const { t } = useTranslation("landing");
  const { id, slot, state } = server;
  const group = t(`network.groups.${server.group}`);
  const running = state === "running";
  // Still a button while it starts, stops or falls apart, so the keyboard's focus stays where it is.
  return (
    <button
      type="button"
      className="site"
      style={around(slot)}
      data-slot={slot}
      onFocus={() => onFocus(server)}
      onBlur={() => onFocus(null)}
      aria-disabled={!running}
      aria-label={
        running
          ? t("network.crashServer", { group, players, most })
          : t(`network.${state}`, { group })
      }
      onClick={() => {
        if (running) onCrash(id);
      }}
    >
      <span className="tag" data-state={state}>
        <span className="count">
          {running
            ? t("network.server", { group, players, most })
            : t(`network.${state}`, { group })}
        </span>
        {running && <span className="warning">{t("network.crash")}</span>}
      </span>
    </button>
  );
}
