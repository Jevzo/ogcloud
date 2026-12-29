import assert from "node:assert/strict";
import { test } from "node:test";
import { meGet } from "@ogcloud/api-client";
import { linkedUser } from "../accounts.ts";
import { expectStatus } from "../api.ts";
import { join } from "../bots.ts";
import { playerName, playersOf, scenario } from "../suite.ts";

// The Minecraft account link (D-0106): the player reads a code in chat and the web user confirms it.
const { context } = scenario();

test("a web user links their Minecraft account with the code the player reads in chat", async (t) => {
  const player = await join(context.target, playerName("link"));
  playersOf(t).push(player);

  const user = await linkedUser(t, context, player, "viewer");

  const me = expectStatus(await meGet(user), 200, "Reading the linked user");
  assert.equal(me.linkedPlayerName, player.name);
});
