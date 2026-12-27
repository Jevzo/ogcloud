import assert from "node:assert/strict";
import { test } from "node:test";
import { type AuditEntryView, logAudit } from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import { join } from "../bots.ts";
import { GROUPS } from "../seed.ts";
import {
  giveRank,
  groupOf,
  playerName,
  playersOf,
  runningServer,
  scenario,
} from "../suite.ts";
import { eventually } from "../wait.ts";

// What admins do in game goes past the API, which still names them in the audit log (D-0352).
const { context } = scenario();

test("an admin's console command and move in game stand in the audit log under their player", async (t) => {
  const admin = await join(context.target, playerName("adm"));
  playersOf(t).push(admin);
  const uuid = await giveRank(t, context.api, admin.name, {
    id: playerName("e2e"),
    permissions: { "ogcloud.admin.*": "Everything of OgCloud's in game" },
  });
  const server = await runningServer(context.api, GROUPS.folia);
  const say = `say ${playerName("hi")}`;

  // The rank reaches the proxy and the gateway a moment later; until then they refuse.
  const recorded = (
    line: string,
    found: (entry: AuditEntryView) => boolean,
  ): Promise<AuditEntryView> =>
    eventually(`"${line}" to stand in the audit log`, async () => {
      admin.bot.chat(line);
      const { items } = expectStatus(
        await logAudit({ actor: `player:${uuid}` }, context.api),
        200,
        "Reading the audit log",
      );
      return items.find(found);
    });
  const command = await recorded(
    `/ogcloud command server ${server} ${say}`,
    ({ action }) => action === "POST /api/v1/commands",
  );
  const move = await recorded(
    `/ogcloud player transfer ${admin.name} ${GROUPS.folia}`,
    ({ action }) => action === "POST /api/v1/players/{uuid}/transfer",
  );

  assert.equal(command.targetId, server);
  assert.deepEqual(command.metadata, { command: say });
  assert.equal(move.targetId, uuid);
  assert.deepEqual(move.metadata, { groupId: GROUPS.folia });
  await eventually(`${admin.name} to reach ${GROUPS.folia}`, async () =>
    (await groupOf(context.api, admin.name)) === GROUPS.folia
      ? GROUPS.folia
      : undefined,
  );
});
