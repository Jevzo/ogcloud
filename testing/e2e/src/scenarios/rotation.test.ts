import assert from "node:assert/strict";
import { test } from "node:test";
import { networkRotateForwardingToken, serverList } from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import { join } from "../bots.ts";
import { SERVERS_NAMESPACE, secretValue } from "../cluster.ts";
import { GROUPS } from "../seed.ts";
import { finishedJob, groupOf, playerName, scenario } from "../suite.ts";
import { eventually } from "../wait.ts";

// The forwarding token rotates end to end (D-0078, D-0152): a new token in Infisical, synced into the Secret, the
// proxies rolled onto it, the old one removed. Players still join afterwards.
// Infisical may serve the old tokens from its cache for 15 minutes after a write.
const ROTATION_TIMEOUT_MS = 1_800_000;
const { context, players } = scenario();

const proxies = async () =>
  expectStatus(
    await serverList({ groupId: GROUPS.proxy }, context.api),
    200,
    "Listing the proxies",
  ).map((server) => server.id);

/** The tokens the servers accept, one per line. */
const tokens = async () =>
  (
    await secretValue(
      context.target,
      "ogcloud-forwarding",
      "tokens",
      SERVERS_NAMESPACE,
    )
  )
    .split("\n")
    .filter((token) => token !== "");

test("rotating the forwarding token rolls the proxies, and players still join", async () => {
  const before = await proxies();
  const old = await tokens();
  const job = expectStatus(
    await networkRotateForwardingToken(context.api),
    202,
    "Starting the rotation",
  );

  await finishedJob(context.api, job, ROTATION_TIMEOUT_MS);
  const after = await proxies();
  assert.ok(
    before.every((id) => !after.includes(id)),
    `proxies ${before.join(", ")} were not replaced`,
  );
  const left = await tokens();
  assert.equal(left.length, 1, "the servers accept more than the new token");
  assert.ok(!old.includes(left[0] ?? ""), "the token is still the old one");

  const name = playerName("rot");
  players.push(await join(context.target, name));
  assert.equal(
    await eventually(`${name} to be on a backend`, () =>
      groupOf(context.api, name),
    ),
    GROUPS.lobby,
  );
});
