import {
  type RefObject,
  useCallback,
  useEffect,
  useReducer,
  useRef,
  useState,
} from "react";
import {
  BEAT,
  crash,
  type Network,
  openNetwork,
  type Rules,
  step,
} from "../network/network.ts";
import { type Random, seeded } from "../network/random.ts";
import { CROWD, NARROW, OPENING, WIDE } from "../network/rules.ts";

/** From this width on, all nine islands show; styles.css cuts the drawing below it. */
const WIDE_SCREEN = "(min-width: 700px)";
const STILL = "(prefers-reduced-motion: reduce)";
const SEED = 7;
/** How long the page is looked at before its evening begins. */
const OPENING_PAUSE = 1_200;

interface State {
  network: Network;
  random: Random;
  rules: Rules;
  /** The most players the slider takes. */
  crowd: number;
  /** How many players come by themselves, until a visitor takes over. */
  evening: number | null;
}

type Action =
  | { kind: "beat" }
  | { kind: "want"; players: number }
  | { kind: "crash"; server: number }
  | { kind: "screen"; screen: Screen };

interface Screen {
  wide: boolean;
  /** Whether the visitor wants no motion. */
  still: boolean;
}

/** What the page is built with. It opens the same way everywhere, so nothing jumps once the visitor's screen is known. */
const UNKNOWN_SCREEN: Screen = { wide: true, still: true };

function open({ wide, still }: Screen): State {
  const random = seeded(SEED);
  const rules = { ...(wide ? WIDE : NARROW), wander: !still };
  const { evening, most } = wide ? CROWD.wide : CROWD.narrow;
  return {
    network: openNetwork(OPENING.players, OPENING.servers, rules, random),
    random,
    rules,
    crowd: most,
    evening: still ? null : evening,
  };
}

function reduce(state: State, action: Action): State {
  const { network, random, rules, evening } = state;
  switch (action.kind) {
    case "beat": {
      const coming = evening !== null && network.wanted < evening;
      const next = coming
        ? { ...network, wanted: network.wanted + 1 }
        : network;
      return {
        ...state,
        network: step(next, rules, random),
        evening: coming ? evening : null,
      };
    }
    case "want":
      return {
        ...state,
        network: { ...network, wanted: action.players },
        evening: null,
      };
    case "crash":
      return {
        ...state,
        network: crash(network, rules, random, action.server),
        evening: null,
      };
    case "screen": {
      const next = open(action.screen);
      if (network.time === 0) return next;
      const wanted = Math.min(network.wanted, next.crowd);
      return {
        ...next,
        network: { ...next.network, wanted },
        evening: evening === null ? null : next.evening,
      };
    }
  }
}

/** The simulated network, which runs while the visitor can see it and has not paused it. */
export function useNetwork(stage: RefObject<HTMLElement | null>) {
  const [{ network, rules, crowd }, act] = useReducer(
    reduce,
    UNKNOWN_SCREEN,
    open,
  );
  const [paused, setPaused] = useState(false);
  const [still, setStill] = useState(false);
  const visible = useVisible(stage);
  // Without motion nothing happens by itself; a visitor's own changes still do.
  const [touched, setTouched] = useState(false);
  const running = visible && !paused && (!still || touched);

  useEffect(() => {
    const wide = window.matchMedia(WIDE_SCREEN);
    const noMotion = window.matchMedia(STILL);
    // A phone that is turned gets a network of the other size, into which as many players come.
    const look = () => {
      setStill(noMotion.matches);
      const screen = { wide: wide.matches, still: noMotion.matches };
      act({ kind: "screen", screen });
    };
    look();
    wide.addEventListener("change", look);
    noMotion.addEventListener("change", look);
    return () => {
      wide.removeEventListener("change", look);
      noMotion.removeEventListener("change", look);
    };
  }, []);

  const beatAt = useRef(0);
  useEffect(() => {
    if (!running) return;
    let timer: number | undefined;
    const beat = () => {
      beatAt.current = performance.now();
      act({ kind: "beat" });
    };
    const start = window.setTimeout(
      () => {
        beat();
        timer = window.setInterval(beat, BEAT);
      },
      beatAt.current === 0 ? OPENING_PAUSE : 0,
    );
    return () => {
      window.clearTimeout(start);
      window.clearInterval(timer);
    };
  }, [running]);

  const time = useRef(network.time);
  time.current = network.time;
  const now = useCallback(() => time.current, []);

  return {
    network,
    rules,
    crowd,
    still,
    paused,
    touched,
    now,
    togglePause: () => setPaused((was) => !was),
    want: (players: number) => {
      setTouched(true);
      setPaused(false);
      act({ kind: "want", players });
    },
    crash: (server: number) => {
      setTouched(true);
      setPaused(false);
      act({ kind: "crash", server });
    },
  };
}

function useVisible(stage: RefObject<HTMLElement | null>): boolean {
  const [onScreen, setOnScreen] = useState(false);
  const [open, setOpen] = useState(true);
  useEffect(() => {
    const element = stage.current;
    if (!element) return;
    const observer = new IntersectionObserver(([entry]) =>
      setOnScreen(entry?.isIntersecting ?? false),
    );
    observer.observe(element);
    const update = () => setOpen(!document.hidden);
    document.addEventListener("visibilitychange", update);
    return () => {
      observer.disconnect();
      document.removeEventListener("visibilitychange", update);
    };
  }, [stage]);
  return onScreen && open;
}
