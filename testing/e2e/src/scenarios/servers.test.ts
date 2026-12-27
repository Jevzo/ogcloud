import assert from "node:assert/strict";
import { test } from "node:test";
import { type ServerVitalsView, serverGet } from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import { GROUPS } from "../seed.ts";
import { runningServer, scenario } from "../suite.ts";
import { eventually } from "../wait.ts";

// What a server's plugin measures travels through the gateway, Kafka and the live record to the dashboard (D-0355).
const { context } = scenario();
const MOST_TPS = 20;

for (const group of [GROUPS.lobby, GROUPS.legacy, GROUPS.fabric]) {
  test(`a ${group} server shows its ticks and memory`, async () => {
    const vitals = await vitalsOf(group);

    assert.ok(vitals.tps != null && vitals.tps > 0 && vitals.tps <= MOST_TPS);
    assert.ok(vitals.mspt != null && vitals.mspt > 0);
    assertMemory(vitals);
  });
}

test("a proxy shows its memory and no ticks", async () => {
  const vitals = await vitalsOf(GROUPS.proxy);

  assert.equal(vitals.tps ?? null, null);
  assert.equal(vitals.mspt ?? null, null);
  assertMemory(vitals);
});

/** What a running server of [group] last reported. */
async function vitalsOf(group: string): Promise<ServerVitalsView> {
  const id = await runningServer(context.api, group);
  return eventually(`${group} server ${id} to report`, async () => {
    const server = await serverGet(id, context.api);
    return (
      expectStatus(server, 200, `Reading server ${id}`).vitals ?? undefined
    );
  });
}

function assertMemory(vitals: ServerVitalsView): void {
  assert.ok(vitals.memoryUsedBytes > 0);
  assert.ok(vitals.memoryUsedBytes <= vitals.memoryMaxBytes);
}
