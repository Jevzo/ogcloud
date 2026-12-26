import assert from "node:assert/strict";
import { test } from "node:test";
import { ApiError } from "../request.ts";
import { type ApiConnection, withToken } from "./connection.ts";

const refusedWith = (status: number) =>
  new ApiError("POST", "/api/v1/groups", status, undefined, "");

/** A connection whose tokens count up, each only after the one before was turned down. */
function counting() {
  const refused: string[] = [];
  const connection: ApiConnection = {
    accessToken: async () => `access-${refused.length + 1}`,
    refused: (token) => refused.push(token),
  };
  return { connection, refused };
}

test("a call the API turns down for its token goes out once more with a new one", async () => {
  const { connection, refused } = counting();
  const sent: (string | undefined)[] = [];

  const answer = await withToken(connection, async ({ token }) => {
    sent.push(token);
    if (token === "access-1") throw refusedWith(401);
    return "created";
  });

  assert.equal(answer, "created");
  assert.deepEqual(sent, ["access-1", "access-2"]);
  assert.deepEqual(refused, ["access-1"]);
});

test("a second refusal is final, and other refusals are never repeated", async () => {
  for (const [status, calls] of [
    [401, 2],
    [403, 1],
    [503, 1],
  ] as const) {
    const { connection } = counting();
    let sent = 0;
    await assert.rejects(
      withToken(connection, async () => {
        sent += 1;
        throw refusedWith(status);
      }),
      (error: unknown) => error instanceof ApiError && error.status === status,
    );
    assert.equal(sent, calls, `${status}`);
  }
});

test("an anonymous call has no token to renew", async () => {
  let sent = 0;
  await assert.rejects(
    withToken({}, async () => {
      sent += 1;
      throw refusedWith(401);
    }),
  );
  assert.equal(sent, 1);
});
