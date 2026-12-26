import assert from "node:assert/strict";
import { after, test } from "node:test";
import {
  groupCreate,
  groupDelete,
  serverList,
  serverRequest,
  serverStop,
  type TemplateVersionView,
  templateList,
  templatePromote,
  templateUpload,
} from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import { kubectl, SERVERS_NAMESPACE } from "../cluster.ts";
import { playerName, runningServer, scenario } from "../suite.ts";
import { tarGz } from "../tar.ts";
import { eventually } from "../wait.ts";

// A STATIC group's files live on its volume, are saved when its server stops (D-0123), and give way to a template an
// admin chose only after that (D-0320).
const FILE = "ogcloud-e2e.txt";
const STOP_TIMEOUT_MS = 180_000;
const { context } = scenario();
const groupId = `static-${playerName("")}`;

after(async () => {
  expectStatus(
    await groupDelete(groupId, context.api),
    202,
    `Deleting group ${groupId}`,
  );
});

test("a STATIC server's files outlive a stop, and a template chosen after it comes in", async () => {
  await createGroup();
  const uploaded = expectStatus(
    await templateUpload(
      groupId,
      new Blob([tarGz({ [FILE]: "from the template" })]),
      context.api,
    ),
    201,
    "Uploading the template",
  );

  const first = await start();
  assert.equal(await onServer(first, `cat ${FILE}`), "from the template");
  await onServer(first, `printf %s 'played on' > ${FILE}`);
  await stop(first);

  const saved = await versions();
  assert.equal(saved.length, 2, "The stop saved one version");
  assert.equal(saved.find(({ active }) => active)?.source, "PUSH");

  const second = await start();
  assert.equal(await onServer(second, `cat ${FILE}`), "played on");
  await stop(second);

  expectStatus(
    await templatePromote(groupId, { versionId: uploaded.id }, context.api),
    200,
    "Going back to the uploaded version",
  );
  const third = await start();
  assert.equal(await onServer(third, `cat ${FILE}`), "from the template");
});

// In maintenance the autoscaler leaves the group alone, so only this test starts its servers. PandaSpigot is the
// smallest server, and this one finds room where the crashing group's did (crashloop.test.ts).
async function createGroup(): Promise<void> {
  expectStatus(
    await groupCreate(
      {
        id: groupId,
        type: "STATIC",
        settings: {
          profileId: "pandaspigot-1.8.8",
          scaling: {
            minOnline: 0,
            maxInstances: 1,
            playersPerServer: 1,
            scaleUpThreshold: 0.8,
            scaleDownThreshold: 0.2,
            cooldownSeconds: 30,
          },
          drainTimeoutSeconds: 0,
          maintenance: true,
          resources: {
            memoryRequest: "256Mi",
            memoryLimit: "768Mi",
            cpuRequest: "100m",
          },
          jvmFlags: "",
          storageSize: "1Gi",
        },
      },
      context.api,
    ),
    201,
    `Creating group ${groupId}`,
  );
}

/** Starts the group's server and returns its id once it runs. */
async function start(): Promise<string> {
  expectStatus(
    await serverRequest({ groupId }, context.api),
    202,
    "Requesting a server",
  );
  return runningServer(context.api, groupId);
}

/** Stops the server and waits until it is gone, which it is once its files are saved. */
async function stop(id: string): Promise<void> {
  expectStatus(await serverStop(id, context.api), 202, "Stopping the server");
  await eventually(
    `server ${id} to be gone`,
    async () =>
      expectStatus(
        await serverList({ groupId }, context.api),
        200,
        "Listing the servers",
      ).length === 0
        ? true
        : undefined,
    STOP_TIMEOUT_MS,
  );
}

async function versions(): Promise<TemplateVersionView[]> {
  return expectStatus(
    await templateList(groupId, context.api),
    200,
    "Listing the versions",
  );
}

/** What [command] prints in the server's own directory. */
async function onServer(id: string, command: string): Promise<string> {
  return kubectl(
    context.target,
    [
      "exec",
      `${groupId}-${id.replaceAll("-", "")}`,
      "--container",
      "server",
      "--",
      "sh",
      "-c",
      command,
    ],
    SERVERS_NAMESPACE,
  );
}
