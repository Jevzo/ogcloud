import assert from "node:assert/strict";
import { after, test } from "node:test";
import {
  crashLoopResume,
  groupCreate,
  groupDelete,
  overviewGet,
} from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import { playerName, scenario } from "../suite.ts";
import { eventually } from "../wait.ts";

// A group whose servers never start is backed off and then paused (D-0069's latch), not restarted forever. Five
// failures pause it, with backoffs from 15 s that double, so this takes about five minutes.
const PAUSE_TIMEOUT_MS = 600_000;
const { context } = scenario();
const groupId = `crash-${playerName("")}`;

after(async () => {
  expectStatus(
    await groupDelete(groupId, context.api),
    202,
    `Deleting group ${groupId}`,
  );
});

test("a group whose servers keep crashing is paused until an admin resumes it", async () => {
  expectStatus(
    await groupCreate(
      {
        id: groupId,
        type: "DYNAMIC",
        settings: {
          profileId: "paper-26.3",
          scaling: {
            minOnline: 1,
            maxInstances: 1,
            playersPerServer: 1,
            scaleUpThreshold: 0.8,
            scaleDownThreshold: 0.2,
            cooldownSeconds: 30,
          },
          drainTimeoutSeconds: 0,
          maintenance: false,
          resources: {
            // The limit is Paper's minimum (D-0177). These servers crash before they use any of it, and one that finds
            // no room on a full node waits for its deadline instead of crashing, too slowly to be paused in time.
            memoryRequest: "256Mi",
            memoryLimit: "1536Mi",
            cpuRequest: "100m",
          },
          // The JVM refuses to start with an option it does not know.
          jvmFlags: "-XX:+OgCloudE2eNoSuchOption",
        },
      },
      context.api,
    ),
    201,
    `Creating group ${groupId}`,
  );

  await eventually(
    `${groupId} to be paused`,
    async () => ((await paused()) ? true : undefined),
    PAUSE_TIMEOUT_MS,
  );

  expectStatus(
    await crashLoopResume(groupId, context.api),
    204,
    `Resuming ${groupId}`,
  );
  assert.equal(await paused(), false);
});

async function paused(): Promise<boolean | undefined> {
  const { groups } = expectStatus(
    await overviewGet(context.api),
    200,
    "Reading the overview",
  );
  return groups.find((group) => group.id === groupId)?.crashLoopPaused;
}
