import assert from "node:assert/strict";
import { test } from "node:test";
import {
  importModrinth,
  importServerPack,
  importUpload,
  type JobView,
  jobGet,
  serverList,
  serverStop,
  templateList,
  templatePromote,
} from "@ogcloud/api-client";
import { expectStatus } from "../api.ts";
import { kubectl } from "../cluster.ts";
import { GROUPS } from "../seed.ts";
import { scenario } from "../suite.ts";
import { eventually } from "../wait.ts";
import { zip } from "../zip.ts";

// Modpacks become templates in the cluster, which downloads their files from Modrinth (D-0266, D-0273). The ids are
// for the Minecraft version of the profiles and move with it.
const LITHIUM = "W9og9eYF";
const LITHIUM_NEOFORGE = "30ONJwHt";
/** Simple Voice Chat for Lunar Client: three server files and an older loader. */
const SMALL_PACK = "qoQUxPAZ";
const GAME_NAMESPACE = "ogcloud-servers";
const START_TIMEOUT_MS = 300_000;
const { context } = scenario();

test("an uploaded pack's mod and config run on the group's next server", async () => {
  const marker = "from the pack's server overrides";
  const pack = zip({
    "modrinth.index.json": JSON.stringify({
      formatVersion: 1,
      game: "minecraft",
      versionId: "1.0.0",
      name: "OgCloud E2E",
      files: [await modrinthFile(LITHIUM)],
      dependencies: { minecraft: "26.3", "fabric-loader": "0.20.1" },
    }),
    "overrides/config/ogcloud-e2e.txt": "from the pack's overrides",
    "server-overrides/config/ogcloud-e2e.txt": marker,
    "client-overrides/options.txt": "guiScale:3",
  });

  const job = await finished(
    expectStatus(
      await importUpload(GROUPS.fabric, new Blob([pack]), context.api),
      202,
      "Importing the pack",
    ),
  );
  const pod = await serverWith(GROUPS.fabric, job);
  const files = await kubectl(
    context.target,
    [
      "exec",
      pod,
      "--container",
      "server",
      "--",
      "sh",
      "-c",
      "cat config/ogcloud-e2e.txt; ls . mods",
    ],
    GAME_NAMESPACE,
  );
  assert.match(files, new RegExp(marker));
  assert.match(files, /ogcloud-fabric\.jar/);
  assert.doesNotMatch(files, /options\.txt/);
  const log = await kubectl(
    context.target,
    ["logs", pod, "--container", "server"],
    GAME_NAMESPACE,
  );
  assert.match(log, /- lithium /);
});

test("a pack from Modrinth is imported, with a note about its older loader", async () => {
  const job = await finished(
    expectStatus(
      await importModrinth(
        GROUPS.fabric,
        { versionId: SMALL_PACK },
        context.api,
      ),
      202,
      "Importing from Modrinth",
    ),
  );

  assert.match(job.message, /asks for fabric-loader/);
  const versions = expectStatus(
    await templateList(GROUPS.fabric, context.api),
    200,
    "Listing the templates",
  );
  const version = versions.find(({ id }) => id === job.id);
  assert.equal(version?.source, "IMPORT");
  assert.equal(version?.active, false);
});

test("a CurseForge server pack runs on NeoForge without its operators and start files", async () => {
  const mod = await modrinthFile(LITHIUM_NEOFORGE);
  const jar = await fetch(mod.downloads[0] ?? "");
  assert.equal(jar.status, 200, "Downloading Lithium for NeoForge");
  const folder = "OgCloud E2E Server Files";
  const pack = zip({
    [`${folder}/variables.txt`]:
      "MINECRAFT_VERSION=26.3\nMODLOADER=NeoForge\nMODLOADER_VERSION=26.3.0.1\n",
    [`${folder}/${mod.path}`]: new Uint8Array(await jar.arrayBuffer()),
    [`${folder}/config/ogcloud-e2e.txt`]: "from the server pack",
    [`${folder}/ops.json`]: JSON.stringify([
      {
        uuid: "00000000-0000-0000-0000-000000000001",
        name: "stranger",
        level: 4,
      },
    ]),
    [`${folder}/run.sh`]: "exit 1",
    [`${folder}/server.jar`]: "not a jar",
  });

  const job = await finished(
    expectStatus(
      await importServerPack(GROUPS.neoforge, new Blob([pack]), context.api),
      202,
      "Importing the server pack",
    ),
  );
  assert.match(job.message, /asks for neoforge 26\.3\.0\.1/);
  assert.match(job.message, /left out the pack's operators/);
  const pod = await serverWith(GROUPS.neoforge, job);

  const files = await kubectl(
    context.target,
    [
      "exec",
      pod,
      "--container",
      "server",
      "--",
      "sh",
      "-c",
      "cat config/ogcloud-e2e.txt ops.json; ls . mods",
    ],
    GAME_NAMESPACE,
  );
  assert.match(files, /from the server pack/);
  assert.match(files, /lithium-neoforge/);
  assert.doesNotMatch(files, /stranger|run\.sh|^server\.jar$/m);
});

async function finished(job: JobView): Promise<JobView> {
  const ended = await eventually(`${job.kind} ${job.id} to end`, async () => {
    const now = expectStatus(
      await jobGet(job.id, context.api),
      200,
      "Reading the job",
    );
    return now.finishedAt === null ? undefined : now;
  });
  assert.equal(ended.state, "SUCCEEDED", ended.message);
  return ended;
}

/** Promotes the version [job] imported and replaces the group's server; returns the new server's pod. */
async function serverWith(groupId: string, job: JobView): Promise<string> {
  expectStatus(
    await templatePromote(groupId, { versionId: job.id }, context.api),
    200,
    "Promoting the imported version",
  );
  const before = await runningServer(groupId);
  expectStatus(
    await serverStop(before, context.api),
    202,
    "Stopping the server with the old template",
  );
  const server = await eventually(
    "a server with the pack to run",
    async () => {
      const id = await runningServer(groupId);
      return id === before ? undefined : id;
    },
    START_TIMEOUT_MS,
  );
  return `${groupId}-${server.replaceAll("-", "")}`;
}

/** The one server of [groupId], once it runs. */
async function runningServer(groupId: string): Promise<string> {
  const { id } = await eventually(
    `the ${groupId} server to run`,
    async () => {
      const servers = expectStatus(
        await serverList({ groupId }, context.api),
        200,
        "Listing the servers",
      );
      return servers.find(({ state }) => state === "RUNNING");
    },
    START_TIMEOUT_MS,
  );
  return id;
}

/** The index entry of a mod's file, as Modrinth describes it. */
async function modrinthFile(versionId: string) {
  const response = await fetch(
    `https://api.modrinth.com/v2/version/${versionId}`,
    {
      headers: { "User-Agent": "ogcloud-e2e (github.com/Jevzo/ogcloud)" },
    },
  );
  assert.equal(response.status, 200, `Reading ${versionId} from Modrinth`);
  const { files } = (await response.json()) as {
    files: {
      url: string;
      filename: string;
      size: number;
      hashes: Record<string, string>;
    }[];
  };
  const [file] = files;
  assert.ok(file);
  return {
    path: `mods/${file.filename}`,
    hashes: file.hashes,
    env: { client: "required", server: "required" },
    downloads: [file.url],
    fileSize: file.size,
  };
}
