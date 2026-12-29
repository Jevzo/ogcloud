import { randomBytes } from "node:crypto";
import type { TestContext } from "node:test";
import {
  type Call,
  meConfirmMinecraftLink,
  meRequestMinecraftLink,
  userCreate,
  userDelete,
} from "@ogcloud/api-client";
import { as, expectStatus } from "./api.ts";
import { message, type Player } from "./bots.ts";
import { signIn } from "./login.ts";
import { playerName, type Suite } from "./suite.ts";

/**
 * The API as a new user with [roleId], linked to [player] with the code they read in chat (D-0106), until [t] ends.
 * A linked user's name follows the player's, so this is never the seed's owner.
 */
export async function linkedUser(
  t: TestContext,
  { target, state, api }: Suite,
  player: Player,
  roleId: string,
): Promise<Call> {
  const owner = await signIn(target, state.owner);
  const login = {
    username: playerName("web"),
    password: randomBytes(24).toString("base64url"),
  };
  const email = `${login.username}@ogcloud.localhost`;
  const { id } = expectStatus(
    await userCreate(
      { ...login, email, roleId },
      as(target, owner.accessToken),
    ),
    201,
    `Creating a ${roleId}`,
  );
  t.after(async () =>
    expectStatus(await userDelete(id, api), 204, "Deleting the linked user"),
  );
  const user = as(target, (await signIn(target, login)).accessToken);
  expectStatus(
    await meRequestMinecraftLink({ playerName: player.name }, user),
    202,
    "Requesting the link code",
  );
  const [code = ""] = await message(player, /\b\d{6}\b/);
  expectStatus(
    await meConfirmMinecraftLink({ code }, user),
    200,
    "Confirming the link code",
  );
  return user;
}
