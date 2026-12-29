import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { landingResources } from "@ogcloud/i18n/landing";

const { game } = landingResources.en.landing.moderation;
const messages = new Map(
  readFileSync(
    new URL(
      "../../../../integrations/node-core/src/main/resources/io/ogwars/cloud/node/core/messages.properties",
      import.meta.url,
    ),
    "utf8",
  )
    .split("\n")
    .map((line) => line.split(/ = (?:\\ )?(.*)/, 2) as [string, string]),
);

type Texts = { [key: string]: string | Texts };

const flat = (texts: Texts, under = ""): [string, string][] =>
  Object.entries(texts).flatMap(([key, text]) =>
    typeof text === "string"
      ? [[under + key, text]]
      : flat(text, `${under}${key}.`),
  );

// The page closes its colours and doubles its braces, which the game's texts do not.
const asInGame = (text: string) =>
  text
    .replaceAll(/<\/\w+>/g, "")
    .replaceAll("{{", "{")
    .replaceAll("}}", "}");
/** A colour starts before or after a space alike. */
const unspaced = (text: string | undefined) => text?.replaceAll(" ", "");

test("the page's chat says what the game says", () => {
  for (const [key, text] of flat(game))
    assert.equal(unspaced(asInGame(text)), unspaced(messages.get(key)), key);
});
