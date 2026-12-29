import {
  type MinecraftColour,
  minecraftColours,
  shadowOf,
} from "@ogcloud/ui/minecraft";
import type { ParseKeys } from "i18next";
import type { ReactNode } from "react";
import { Trans, useTranslation } from "react-i18next";

/** A line of the game's chat: texts of the catalog one after the other, and what stands in them. */
export interface ChatLine {
  texts: readonly ParseKeys<"landing">[];
  values?: Readonly<Record<string, string>>;
}

/** What a player reads in the game's chat, drawn as the game draws it. */
export function Chat({
  reader,
  lines,
}: {
  reader: string;
  lines: readonly ChatLine[];
}) {
  const { t } = useTranslation("landing");
  return (
    <figure>
      <figcaption className="mb-1.5 text-note text-text-2">
        {t("moderation.reads", { name: reader })}
      </figcaption>
      <div className="chat">
        {lines.map(({ texts, values = {} }, index) => (
          <p key={index}>
            {texts.map((text) => (
              <span key={text}>
                <Trans
                  t={t}
                  i18nKey={text}
                  values={values}
                  components={COLOURS}
                />{" "}
              </span>
            ))}
          </p>
        ))}
      </div>
    </figure>
  );
}

/** The game's colours, which the catalog's texts name as the game's own messages do. */
const COLOURS = Object.fromEntries(
  Object.entries(minecraftColours).map(([name, colour]) => [
    name,
    <Coloured key={name} colour={colour} />,
  ]),
);

function Coloured({
  colour,
  children,
}: {
  colour: (typeof minecraftColours)[MinecraftColour];
  children?: ReactNode;
}) {
  return (
    <span
      style={{
        color: colour,
        textShadow: `0.125em 0.125em 0 ${shadowOf(colour)}`,
      }}
    >
      {children}
    </span>
  );
}
