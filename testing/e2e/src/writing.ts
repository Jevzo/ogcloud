import assert from "node:assert/strict";
import { once } from "node:events";
import { message, type Player } from "./bots.ts";
import { eventually } from "./wait.ts";

// What players write beside the chat, each with the thing it takes, which the server's console gives them.

/** Runs a command on the console of the server the player is on. */
export type Console = (command: string) => Promise<void>;

// Where an anvil shows its user what they would get; it is theirs only once they may take it.
const ANVIL_RESULT = 2;

/** Tells, from now on, whether the server has shown the player a sign or an item of theirs with a text on it. */
function watchThings(player: Player): (text: string) => boolean {
  const seen: string[] = [];
  const see = (thing: unknown) => {
    seen.push(
      JSON.stringify(thing, (_, value) =>
        typeof value === "bigint" ? String(value) : value,
      ),
    );
  };
  const { _client: client } = player.bot;
  client.on("tile_entity_data", see);
  client.on("set_slot", (one: { slot: number }) => {
    if (one.slot !== ANVIL_RESULT) see(one);
  });
  client.on("window_items", (all: { items: unknown[] }) => {
    see({ ...all, items: all.items.toSpliced(ANVIL_RESULT, 1) });
  });
  return (text) => seen.some((thing) => thing.includes(text));
}

/** Puts [block] beside the player, on a floor of its own, and waits until they see it. */
async function blockBeside(player: Player, run: Console, block: string) {
  const at = player.bot.entity.position.floored().offset(1, 0, 0);
  const place = `${at.x} ${at.y} ${at.z}`;
  await run(`setblock ${at.x} ${at.y - 1} ${at.z} stone`);
  await run(`setblock ${place} air`);
  await run(`setblock ${place} ${block}`);
  return eventually(`${player.name} to see the ${block}`, () => {
    const seen = player.bot.blockAt(at);
    return seen?.name === block ? seen : undefined;
  });
}

/** Gives the player [item] and waits until they have it. */
async function given(player: Player, run: Console, item: string) {
  await run(`give ${player.name} ${item}`);
  return eventually(`${player.name} to have a ${item}`, () =>
    player.bot.inventory.items().find(({ name }) => name === item),
  );
}

/** Writes [text] on a new sign. */
async function writeOnSign(
  player: Player,
  run: Console,
  text: string,
): Promise<void> {
  const sign = await blockBeside(player, run, "oak_sign");
  await player.bot.lookAt(sign.position.offset(0.5, 0.5, 0.5), true);
  // The server takes a text only from whom it opened the sign for.
  const opened = once(player.bot._client, "open_sign_entity");
  await player.bot.activateBlock(sign);
  await opened;
  player.bot.updateSign(sign, text);
}

/** Writes [text] into a new book. */
async function writeInBook(
  player: Player,
  run: Console,
  text: string,
): Promise<void> {
  // While another window is open, such as an anvil's, the server tells of the inventory only in there.
  const { currentWindow } = player.bot;
  if (currentWindow) player.bot.closeWindow(currentWindow);
  const book = await given(player, run, "writable_book");
  // It waits for the book to show the text, which a refused one never does.
  await player.bot.writeBook(book.slot, [text]);
}

interface Attempts {
  writer: Player;
  reader: Player;
  run: Console;
  /** What nobody may get to read. */
  words: string;
  /** How often the writer was told that they cannot write that. */
  told: () => number;
  /** 1.8 opens a sign only for whoever placed it, and the bots cannot work its anvils. */
  legacy: boolean;
}

/** Writes [words] in every way others could read them, each of which has to be refused. */
export async function expectRefusedEverywhere({
  writer,
  reader,
  run,
  words,
  told,
  legacy,
}: Attempts): Promise<void> {
  const isShown = watchThings(writer);
  const chat = (line: string) => async () => writer.bot.chat(line);
  const ways: Record<string, () => Promise<void>> = {
    chat: chat(words),
    "/msg": chat(`/msg ${reader.name} ${words}`),
    "/me": chat(`/me ${words}`),
    "a book": () => writeInBook(writer, run, words),
    ...(legacy
      ? {}
      : {
          "a sign": () => writeOnSign(writer, run, words),
          "an anvil": () => nameAtAnvil(writer, run, words),
        }),
  };
  for (const [way, write] of Object.entries(ways)) {
    const before = told();
    await Promise.race([
      eventually(`${way} to be refused`, () =>
        told() > before ? true : undefined,
      ),
      // What was refused is waited for in vain; one that fails before says why nothing was refused.
      write().then(() => new Promise(() => {})),
    ]);
  }
  assert.ok(!isShown(words), "No sign, book or sword bears the words");
  assert.deepEqual(
    reader.messages.filter((text) => text.includes(words)),
    [],
  );
}

/** Writes [text] into the chat and a book, which both have to work. */
export async function expectWritable(
  { writer, reader, run }: Pick<Attempts, "writer" | "reader" | "run">,
  text: string,
): Promise<void> {
  const isShown = watchThings(writer);
  writer.bot.chat(text);
  await message(reader, new RegExp(text));
  await writeInBook(writer, run, text);
  assert.ok(isShown(text), "A book that may be written shows its text");
}

/** Gives a sword the name [text] at an anvil and takes it, which a refused one never lets happen. */
async function nameAtAnvil(
  player: Player,
  run: Console,
  text: string,
): Promise<void> {
  await run(`experience add ${player.name} 30 levels`);
  await eventually(`${player.name} to have levels`, () =>
    player.bot.experience.level > 0 ? true : undefined,
  );
  const sword = await given(player, run, "diamond_sword");
  const anvil = await blockBeside(player, run, "anvil");
  await player.bot.lookAt(anvil.position.offset(0.5, 0.5, 0.5), true);
  const window = await player.bot.openAnvil(anvil);
  await window.rename(sword, text);
}
