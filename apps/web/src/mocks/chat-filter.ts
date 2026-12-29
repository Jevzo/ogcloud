import type {
  ChatRuleSettings,
  TryChatRuleRequest,
  TryChatRuleView,
} from "@ogcloud/api-client";

// Stands in for the API's "Try a message" in the screenshots and the demo. The one real filter is contracts/text's
// (D-0366), which also sees through letters drawn out or set apart and tells many more look-alikes apart.

const LOOK_ALIKES: Readonly<Record<string, string>> = {
  "0": "o",
  "1": "i",
  "3": "e",
  "4": "a",
  "5": "s",
  "7": "t",
  "@": "a",
  $: "s",
};
const ADDRESS = /(?:https?:\/\/)?((?:[\w-]+\.)+[a-z]{2,})/gi;
const LEAST_REPEATED = 4;
const ANYTHING = "*";

const plain = (text: string) =>
  text
    .toLowerCase()
    .replaceAll(/[013457@$]/g, (sign) => LOOK_ALIKES[sign] ?? sign);

function hasWord(text: string, listed: string): boolean {
  const word = plain(listed).replaceAll(ANYTHING, "");
  const letters = "\\p{L}";
  const quoted = word.replaceAll(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const before = listed.startsWith(ANYTHING) ? "" : `(?<!${letters})`;
  const after = listed.endsWith(ANYTHING) ? "" : `(?!${letters})`;
  return new RegExp(`${before}${quoted}${after}`, "u").test(plain(text));
}

const shouted = (
  text: string,
  { capitalPercent, capitalLetters }: ChatRuleSettings,
) => {
  const letters = text.match(/\p{L}/gu)?.length ?? 0;
  const capitals = text.match(/\p{Lu}/gu)?.length ?? 0;
  return (
    letters >= (capitalLetters ?? 0) &&
    capitals * 100 >= letters * (capitalPercent ?? 0)
  );
};

/** Whether a rule holds a message back, and for which of its words or addresses. */
export function attemptOf({
  settings,
  text,
}: TryChatRuleRequest): TryChatRuleView {
  const forPart = (part: string | undefined) => ({
    held: part !== undefined,
    part: part ?? null,
  });
  switch (settings.kind) {
    case "WORDS":
      return forPart(settings.words.find((word) => hasWord(text, word)));
    case "LINKS":
      return forPart(
        [...text.matchAll(ADDRESS)]
          .map(([, host = ""]) => host.toLowerCase())
          .find((host) =>
            settings.allowedAddresses.every(
              (allowed) => host !== allowed && !host.endsWith(`.${allowed}`),
            ),
          ),
      );
    case "REPEATS":
      return { held: text.trim().length >= LEAST_REPEATED, part: null };
    case "CAPITALS":
      return { held: shouted(text, settings), part: null };
  }
}
