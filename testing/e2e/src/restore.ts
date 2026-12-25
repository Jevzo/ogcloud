import { createHash } from "node:crypto";
import { readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import {
  type Call,
  getTemplateDownloadUrl,
  groupList,
  overviewGet,
  setupStatus,
  type TemplateVersionView,
  templateList,
  templatePromote,
  templateUpload,
} from "@ogcloud/api-client";
import { anonymous, expectStatus } from "./api.ts";
import { signIn } from "./login.ts";
import { awaitRunningGroups, GROUPS } from "./seed.ts";
import { type Suite, suite } from "./suite.ts";
import { tarGz } from "./tar.ts";
import { eventually } from "./wait.ts";

// The restore drill (T-0607): `snapshot` records what a backup must bring back and `verify` checks a restored cluster, as
// after an upgrade. In between, `outrun` gives the lobby a template too late for the templates' copy, but not for the
// database's, and `settle` waits until the restored lobby is back on the older one (D-0336).

/** Each group's template versions, which must come back with the same ids and contents. */
type Snapshot = Readonly<Record<string, readonly TemplateVersionView[]>>;

const FILE = "restore.json";

/** The controller looks once a minute, after the job that copies the templates back. */
const TEMPLATES_BACK_MS = 300_000;

async function snapshot({ api, target }: Suite): Promise<void> {
  const [seeded] = expectStatus(
    await templateList(GROUPS.lobby, api),
    200,
    "Listing the lobby's templates",
  );
  if (seeded === undefined) throw new Error("The lobby has no template");
  await promote(api, seeded);
  const taken = await read(api);
  await writeFile(
    join(target.stateDir, FILE),
    `${JSON.stringify(taken, null, 2)}\n`,
    { mode: 0o600 },
  );
  console.log(`Recorded ${Object.keys(taken).length} groups`);
}

async function outrun({ api }: Suite): Promise<void> {
  const archive = tarGz({ "ogcloud-e2e.txt": "Newer than the last copy.\n" });
  const newer = expectStatus(
    await templateUpload(GROUPS.lobby, new Blob([archive]), api),
    201,
    "Uploading the lobby's newer template",
  );
  await promote(api, newer);
  console.log("Gave the lobby a template no copy has");
}

/** The newer template's row comes back without its archive, so the lobby returns to the one the copy has. */
async function settle({ api }: Suite): Promise<void> {
  await eventually(
    "the lobby to go back to its older template",
    async () => {
      const { problems } = expectStatus(
        await overviewGet(api),
        200,
        "Reading the overview",
      );
      return problems.find(
        ({ kind, detail }) =>
          kind === "TEMPLATES_LOST" && detail === GROUPS.lobby,
      );
    },
    TEMPLATES_BACK_MS,
  );
  console.log("The lobby went back to the template the copy has");
}

async function promote(api: Call, version: TemplateVersionView): Promise<void> {
  expectStatus(
    await templatePromote(GROUPS.lobby, { versionId: version.id }, api),
    200,
    "Activating the lobby's template",
  );
}

async function verify({ api, target, state }: Suite): Promise<void> {
  const expected = JSON.parse(
    await readFile(join(target.stateDir, FILE), "utf8"),
  ) as Snapshot;
  if (
    expectStatus(await setupStatus(anonymous(target)), 200, "Reading setup")
      .pending
  ) {
    throw new Error("The restored cluster asks for a first owner again");
  }
  // The owner's password and authenticator live in PostgreSQL, the machine client too (every call below uses it).
  await signIn(target, state.owner);
  const actual = await read(api);
  const missing = Object.keys(expected).filter((group) => !(group in actual));
  if (missing.length > 0) {
    throw new Error(`Groups missing after the restore: ${missing.join(", ")}`);
  }
  for (const [group, versions] of Object.entries(expected)) {
    const found = JSON.stringify(actual[group]);
    if (found !== JSON.stringify(versions)) {
      throw new Error(
        `${group}'s templates were ${JSON.stringify(versions)}, now ${found}`,
      );
    }
    for (const version of versions) {
      await expectContent(api, group, version);
    }
  }
  await awaitRunningGroups(api, Object.keys(expected));
  console.log("The restore brought back the owner, the groups and templates");
}

async function read(api: Call): Promise<Snapshot> {
  const groups = expectStatus(await groupList(api), 200, "Listing the groups");
  const taken: Record<string, readonly TemplateVersionView[]> = {};
  for (const { id } of groups) {
    taken[id] = expectStatus(
      await templateList(id, api),
      200,
      `Listing the templates of ${id}`,
    );
  }
  return taken;
}

// The generated client reads bodies as text, so the archive is fetched through the call's own fetch.
async function expectContent(
  api: Call,
  group: string,
  version: TemplateVersionView,
): Promise<void> {
  const send = api.fetch ?? fetch;
  const response = await send(
    `${api.origin}${getTemplateDownloadUrl(group, version.id)}`,
    {},
  );
  if (response.status !== 200) {
    throw new Error(
      `Downloading ${group}'s template ${version.id}: the API answered ${response.status}`,
    );
  }
  const sha256 = createHash("sha256")
    .update(new Uint8Array(await response.arrayBuffer()))
    .digest("hex");
  if (sha256 !== version.sha256) {
    throw new Error(
      `${group}'s template ${version.id} has SHA-256 ${sha256}, not ${version.sha256}`,
    );
  }
}

const COMMANDS = { snapshot, outrun, settle, verify } as const;

if (import.meta.main) {
  const command = Object.keys(COMMANDS).find(
    (name): name is keyof typeof COMMANDS => name === process.argv[2],
  );
  if (command === undefined) {
    throw new Error(`usage: restore.ts <${Object.keys(COMMANDS).join("|")}>`);
  }
  await COMMANDS[command](await suite());
}
