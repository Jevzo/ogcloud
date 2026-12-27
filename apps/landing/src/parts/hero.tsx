import { type CSSProperties, useId, useRef } from "react";
import { useTranslation } from "react-i18next";
import { Diorama } from "../diorama/diorama.tsx";
import { useNetwork } from "../diorama/use-network.ts";
import { Actions } from "./actions.tsx";
import { useNews } from "./news.ts";

/** What OgCloud does, in one sentence and as a network to play with. */
export function Hero() {
  const { t } = useTranslation("landing");
  const stage = useRef<HTMLElement>(null);
  const slider = useId();
  const { network, rules, crowd, still, paused, ...act } = useNetwork(stage);
  const news = useNews(network.news);
  return (
    <section
      ref={stage}
      aria-label={t("network.label")}
      className="wide hero overflow-x-clip"
    >
      <h1 className="hero-title text-display">
        <span className="inline-block">{t("hero.come")}</span>{" "}
        <span className="inline-block">{t("hero.stay")}</span>
      </h1>
      <div className="hero-text">
        <p className="mb-7 text-lead text-text-2">{t("hero.lead")}</p>
        <Actions />
      </div>
      <div className="hero-network">
        <Diorama
          network={network}
          rules={rules}
          still={still}
          paused={paused}
          now={act.now}
          onCrash={act.crash}
        />
      </div>
      <div className="hero-controls">
        <div className="flex items-baseline justify-between">
          <label htmlFor={slider} className="font-label">
            {t("network.players")}
          </label>
          <output
            htmlFor={slider}
            className="text-kpi tabular-nums"
            aria-live="off"
          >
            {network.players.length}
          </output>
        </div>
        <input
          id={slider}
          type="range"
          min={0}
          max={crowd}
          value={network.wanted}
          onChange={({ currentTarget }) =>
            act.want(currentTarget.valueAsNumber)
          }
          className="slider mt-1"
          style={
            { "--share": `${(network.wanted / crowd) * 100}%` } as CSSProperties
          }
        />
        {/* Read out once the visitor has changed something, not while the evening runs by itself. */}
        <p
          role="status"
          aria-live={act.touched ? "polite" : "off"}
          className="mt-3 min-h-[3.2em]"
        >
          {news}
        </p>
        <p className="mt-2 text-note text-text-3">
          {t("network.hint")}{" "}
          {!still && (
            <button
              type="button"
              className="cursor-pointer text-link"
              onClick={act.togglePause}
            >
              {paused ? t("network.resume") : t("network.pause")}
            </button>
          )}
        </p>
      </div>
    </section>
  );
}
