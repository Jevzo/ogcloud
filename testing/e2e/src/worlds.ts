import { execFileSync } from "node:child_process";
import {
  type Call,
  commandRun,
  getTemplateDownloadUrl,
  groupCreate,
  serverList,
  serverRequest,
  serverStop,
  type TemplateVersionView,
  templateList,
} from "@ogcloud/api-client";
import { expectStatus } from "./api.ts";
import { kubectl, SERVERS_NAMESPACE } from "./cluster.ts";
import { runningServer } from "./suite.ts";
import type { Target } from "./target.ts";
import { eventually } from "./wait.ts";

/** A stop ends once the server's files are saved. */
const STOP_TIMEOUT_MS = 180_000;

/** What the scenarios leave in a server's directory in place of a player's work. */
export const PLAYED_FILE = "ogcloud-e2e.txt";

/**
 * A STATIC group on the smallest server, which finds room where the crashing group's did (crashloop.test.ts). It is in
 * maintenance, where the autoscaler leaves it alone, so only the caller starts its servers.
 */
export async function createWorld(api: Call, groupId: string): Promise<void> {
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
            memoryRequest: "128Mi",
            memoryLimit: "768Mi",
            cpuRequest: "100m",
          },
          jvmFlags: "",
          storageSize: "1Gi",
        },
      },
      api,
    ),
    201,
    `Creating group ${groupId}`,
  );
}

/** Starts the group's server and returns its id once it runs. */
export async function startWorld(api: Call, groupId: string): Promise<string> {
  expectStatus(
    await serverRequest({ groupId }, api),
    202,
    `Requesting a server of ${groupId}`,
  );
  return runningServer(api, groupId);
}

/** Stops the group's server and waits until it is gone, which it is once its files are saved. */
export async function stopWorld(
  api: Call,
  groupId: string,
  serverId: string,
): Promise<void> {
  expectStatus(await serverStop(serverId, api), 202, `Stopping ${groupId}`);
  await worldGone(api, groupId, serverId);
}

/** Ends the group's server from its own console, which OgCloud did not ask for, and waits until its files are saved. */
export async function endWorldFromInside(
  { api, target }: { api: Call; target: Target },
  groupId: string,
  serverId: string,
): Promise<void> {
  expectStatus(
    await commandRun({ target: "SERVER", id: serverId, command: "stop" }, api),
    202,
    `Running stop on ${groupId}`,
  );
  // Its record goes as soon as it has ended, its pod only after the save.
  await kubectl(
    target,
    [
      "wait",
      "--for=delete",
      `pod/${podName(groupId, serverId)}`,
      `--timeout=${STOP_TIMEOUT_MS / 1000}s`,
    ],
    SERVERS_NAMESPACE,
  );
}

export async function worldGone(
  api: Call,
  groupId: string,
  serverId: string,
): Promise<void> {
  await eventually(
    `server ${serverId} to be gone`,
    async () =>
      (await serversOf(api, groupId)).some(({ id }) => id === serverId)
        ? undefined
        : true,
    STOP_TIMEOUT_MS,
  );
}

export async function serversOf(api: Call, groupId: string) {
  return expectStatus(
    await serverList({ groupId }, api),
    200,
    `Listing the servers of ${groupId}`,
  );
}

export async function versionsOf(
  api: Call,
  groupId: string,
): Promise<TemplateVersionView[]> {
  return expectStatus(
    await templateList(groupId, api),
    200,
    `Listing the templates of ${groupId}`,
  );
}

const podName = (groupId: string, serverId: string) =>
  `${groupId}-${serverId.replaceAll("-", "")}`;

/** What [command] prints in the server's own directory. */
export async function onServer(
  target: Target,
  groupId: string,
  serverId: string,
  command: string,
): Promise<string> {
  return kubectl(
    target,
    [
      "exec",
      podName(groupId, serverId),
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

/** Waits until a regular save, which servers make while they run, holds [text] in [PLAYED_FILE]. */
export async function awaitRegularSave(
  api: Call,
  groupId: string,
  text: string,
): Promise<TemplateVersionView> {
  return eventually(
    `a regular save of ${groupId} with what was played`,
    async () => {
      const save = (await versionsOf(api, groupId)).find(
        ({ source }) => source === "BACKGROUND",
      );
      if (save === undefined) return undefined;
      const archive = await downloadTemplate(api, groupId, save.id);
      // Fails, and is tried again, while the newest save is from before the file.
      const found = execFileSync("tar", ["-xzOf", "-", PLAYED_FILE], {
        input: archive,
        encoding: "utf8",
        maxBuffer: archive.length + text.length,
        stdio: "pipe",
      });
      return found === text ? save : undefined;
    },
    STOP_TIMEOUT_MS,
  );
}

/** A version as its download. The generated client reads bodies as text, so it goes through the call's own fetch. */
export async function downloadTemplate(
  api: Call,
  groupId: string,
  versionId: string,
): Promise<Uint8Array> {
  const send = api.fetch ?? fetch;
  const response = await send(
    `${api.origin}${getTemplateDownloadUrl(groupId, versionId)}`,
    {},
  );
  if (response.status !== 200) {
    throw new Error(
      `Downloading ${groupId}'s template ${versionId}: the API answered ${response.status}`,
    );
  }
  return new Uint8Array(await response.arrayBuffer());
}
