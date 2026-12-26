import assert from "node:assert/strict";
import { type TestContext, test } from "node:test";
import {
  groupDelete,
  serverKill,
  templatePromote,
  templateUpload,
} from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import { kubectl, SERVERS_NAMESPACE } from "../cluster.ts";
import { playerName, scenario } from "../suite.ts";
import { tarGz } from "../tar.ts";
import {
  awaitRegularSave,
  createWorld,
  endWorldFromInside,
  onServer,
  PLAYED_FILE,
  startWorld,
  stopWorld,
  versionsOf,
  worldGone,
} from "../worlds.ts";

// A STATIC group's files live on its volume, are saved every so often and when its server stops (D-0123, D-0323), and
// give way to a template an admin chose only after that (D-0320).
const { context } = scenario();

test("a STATIC server's files outlive a stop, and a template chosen after it comes in", async (t) => {
  const groupId = await world(t);
  const uploaded = expectStatus(
    await templateUpload(
      groupId,
      new Blob([tarGz({ [PLAYED_FILE]: "from the template" })]),
      context.api,
    ),
    201,
    "Uploading the template",
  );

  const first = await startWorld(context.api, groupId);
  assert.equal(await played(groupId, first), "from the template");
  await play(groupId, first);
  await stopWorld(context.api, groupId, first);

  const saved = await versionsOf(context.api, groupId);
  assert.deepEqual(
    saved.filter(({ source }) => source === "PUSH").map(({ active }) => active),
    [true],
    "The stop saved one version, which is the group's now",
  );

  const second = await startWorld(context.api, groupId);
  assert.equal(await played(groupId, second), "played on");
  await stopWorld(context.api, groupId, second);

  expectStatus(
    await templatePromote(groupId, { versionId: uploaded.id }, context.api),
    200,
    "Going back to the uploaded version",
  );
  const third = await startWorld(context.api, groupId);
  assert.equal(await played(groupId, third), "from the template");
});

// As after a crash, which would otherwise push out every version somebody could go back to (D-0342).
test("what a STATIC server saves after it ended by itself counts as a regular save", async (t) => {
  const groupId = await world(t);
  const server = await startWorld(context.api, groupId);
  await play(groupId, server);

  await endWorldFromInside(context, groupId, server);

  const saves = await versionsOf(context.api, groupId);
  assert.deepEqual(
    new Set(saves.map(({ source }) => source)),
    new Set(["BACKGROUND"]),
  );
  const newest = await awaitRegularSave(context.api, groupId, "played on");
  assert.ok(newest.active, "The group starts from the newest save");
});

test("a STATIC server that was killed and lost its volume comes back from its last regular save", async (t) => {
  const groupId = await world(t);
  const lost = await startWorld(context.api, groupId);
  await play(groupId, lost);
  const { id: saveId } = await awaitRegularSave(
    context.api,
    groupId,
    "played on",
  );

  expectStatus(await serverKill(lost, context.api), 202, "Killing the server");
  await worldGone(context.api, groupId, lost);
  await kubectl(
    context.target,
    ["delete", "persistentvolumeclaim", `static-${groupId}`, "--timeout=2m"],
    SERVERS_NAMESPACE,
  );

  const back = await startWorld(context.api, groupId);
  assert.equal(await played(groupId, back), "played on", `from ${saveId}`);
  assert.match(
    await onServer(context.target, groupId, back, "ls world/region"),
    /\.mca/,
    "The world came back with the file",
  );
});

/** A STATIC group of the test's own, deleted after it. */
async function world(t: TestContext): Promise<string> {
  const groupId = `static-${playerName("")}`;
  await createWorld(context.api, groupId);
  t.after(async () => {
    expectStatus(
      await groupDelete(groupId, context.api),
      202,
      `Deleting group ${groupId}`,
    );
  });
  return groupId;
}

const play = (groupId: string, serverId: string) =>
  onServer(
    context.target,
    groupId,
    serverId,
    `printf %s 'played on' > ${PLAYED_FILE}`,
  );

const played = (groupId: string, serverId: string) =>
  onServer(context.target, groupId, serverId, `cat ${PLAYED_FILE}`);
