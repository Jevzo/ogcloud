import { createHash, randomBytes } from "node:crypto";
import { readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import {
  ApiError,
  type Call,
  type CaseFileView,
  type CaseView,
  caseCounts,
  caseGet,
  type GroupView,
  groupDelete,
  groupList,
  networkGet,
  npcCreate,
  npcList,
  oauthClientList,
  overviewGet,
  permissionGroupCreate,
  permissionGroupDelete,
  permissionGroupList,
  playerKnown,
  rankSet,
  roleCreate,
  roleList,
  serverKill,
  setupStatus,
  type TemplateVersionView,
  templateList,
  templatePromote,
  templateUpload,
  userCreate,
  userList,
} from "@ogcloud/api-client";
import { anonymous, as, expectStatus } from "./api.ts";
import { join as joinAs, leave, message } from "./bots.ts";
import { addFile, bytesOf, openCaseAbout, picture, viewFile } from "./cases.ts";
import { differences } from "./differences.ts";
import { signIn } from "./login.ts";
import { OVERWORLD } from "./npcs.ts";
import { awaitFinishedJobs, awaitRunningGroups, GROUPS } from "./seed.ts";
import { onlinePlayer, runningServer, type Suite, suite } from "./suite.ts";
import { tarGz } from "./tar.ts";
import type { Target } from "./target.ts";
import { eventually } from "./wait.ts";
import {
  awaitRegularSave,
  createWorld,
  downloadTemplate,
  onServer,
  PLAYED_FILE,
  serversOf,
  startWorld,
  stopWorld,
  worldGone,
} from "./worlds.ts";

// The restore drill: `snapshot` records what a backup must bring back, `verify` checks it, as after an upgrade. `lose`
// ends the drill's STATIC server, whose world only its last regular save holds from then on (D-0323). `outrun` gives the lobby a template too late for the templates' copy but not for the database's, `regret` changes
// what a restore to an earlier time leaves out, `settle` waits until the lobby is back on the older template (D-0336).

type Templates = Readonly<Record<string, readonly TemplateVersionView[]>>;

interface Snapshot {
  /** The STATIC server that ran while the snapshot was taken. */
  readonly worldServer: string;
  /** Each group's template versions, which must come back with the same ids and contents. */
  readonly templates: Templates;
  /** What the network's owner set up, as the API shows it. */
  readonly stored: Readonly<Record<string, unknown>>;
  /** Releases up to 2.0.0-alpha.16 know no cases, and their machine client may not read them. */
  readonly evidence?: Evidence | undefined;
}

/** The case about the drill's player, with a picture. */
interface Evidence {
  readonly case: CaseView;
  readonly files: readonly CaseFileView[];
  readonly sha256: string;
}

const FILE = "restore.json";

/** One of each kind of thing the seed makes none of. */
const DRILL = "drill";
const DRILL_PLAYER = "DrillPlayer";
const DRILL_REPORTER = "DrillReporter";
const DRILL_WORLD = "drill-world";
const PLAYED = "Played before the snapshot.";
/** Far from where the scenarios' players stand. */
const DRILL_NPC_AT = 10_000;

/** The controller looks once a minute, after the job that copies the templates back. */
const TEMPLATES_BACK_MS = 300_000;

async function snapshot(suite: Suite): Promise<void> {
  const { api, target } = suite;
  const [seeded] = expectStatus(
    await templateList(GROUPS.lobby, api),
    200,
    "Listing the lobby's templates",
  );
  if (seeded === undefined) throw new Error("The lobby has no template");
  await promote(api, seeded);
  const evidence = await setUp(suite);
  await createWorld(api, DRILL_WORLD);
  const worldServer = await startWorld(api, DRILL_WORLD);
  await onServer(
    target,
    DRILL_WORLD,
    worldServer,
    `printf %s '${PLAYED}' > ${PLAYED_FILE}`,
  );
  const taken: Snapshot = { ...(await read(api)), worldServer, evidence };
  await writeFile(
    join(target.stateDir, FILE),
    `${JSON.stringify(taken, null, 2)}\n`,
    { mode: 0o600 },
  );
  console.log(
    `Recorded ${Object.keys(taken.templates).length} groups and the network's settings, ranks, NPCs, cases and users`,
  );
}

/** A rank with a player who holds it, a case about them, a role with a user who has it, and an NPC. */
async function setUp({
  api,
  target,
  state,
}: Suite): Promise<Evidence | undefined> {
  expectStatus(
    await permissionGroupCreate(
      {
        id: DRILL,
        settings: {
          name: "Drill",
          weight: 5,
          defaultGroup: false,
          display: {
            chatPrefix: "<gold>[Drill]</gold> ",
            chatSuffix: "<gray>:</gray> ",
            nameFormat: "<gradient:#ff8800:#ffee00>{name}</gradient>",
            tabPrefix: "<gold>D</gold> ",
          },
          permissions: { "drill.node": "Kept by a restore" },
        },
      },
      api,
    ),
    201,
    "Creating the drill's rank",
  );
  const player = await joinAs(target, DRILL_PLAYER);
  const { uuid } = await eventually(`${DRILL_PLAYER} to be online`, () =>
    onlinePlayer(api, DRILL_PLAYER),
  );
  const evidence = await report(target, api, uuid);
  leave(player);
  await eventually(`${DRILL_PLAYER} to be offline`, async () =>
    (await onlinePlayer(api, DRILL_PLAYER)) === undefined ? true : undefined,
  );
  expectStatus(
    await rankSet(uuid, { permissionGroupId: DRILL, duration: "1Y" }, api),
    200,
    "Giving the drill's player the rank",
  );
  expectStatus(
    await npcCreate(
      {
        groupId: GROUPS.lobby,
        location: {
          world: OVERWORLD,
          x: DRILL_NPC_AT,
          y: 100,
          z: DRILL_NPC_AT,
          yaw: 90,
          pitch: 0,
        },
        title: "<green>Drill",
        subtitle: "{players} online",
        lookAtPlayers: true,
        rightClick: { groupId: GROUPS.legacy },
      },
      api,
    ),
    201,
    "Creating the drill's NPC",
  );
  // Only owners make roles and hand them out (D-0094).
  const owner = as(target, (await signIn(target, state.owner)).accessToken);
  expectStatus(
    await roleCreate(
      { id: DRILL, name: "Drill", permissions: ["servers:read"] },
      owner,
    ),
    201,
    "Creating the drill's role",
  );
  expectStatus(
    await userCreate(
      {
        username: DRILL,
        email: "drill@ogcloud.localhost",
        password: randomBytes(18).toString("base64url"),
        roleId: DRILL,
      },
      owner,
    ),
    201,
    "Creating the drill's user",
  );
  return evidence;
}

/** Another player reports the drill's one, and somebody adds a picture, as far as the release knows cases and their files. */
async function report(
  target: Target,
  api: Call,
  uuid: string,
): Promise<Evidence | undefined> {
  if (!(await knowsCases(api))) return undefined;
  const reporter = await joinAs(target, DRILL_REPORTER);
  reporter.bot.chat(`/report ${DRILL_PLAYER} spam`);
  await message(reporter, new RegExp(`knows about ${DRILL_PLAYER}`));
  leave(reporter);
  const opened = await openCaseAbout(api, uuid);
  const seen = picture();
  // Until 2.0.0-alpha.17 a case names no files, since it cannot hold any.
  const files =
    "files" in (await readCase(api, opened.id))
      ? [await addFile(api, opened.id, "drill.png", seen)]
      : [];
  return { case: opened, files, sha256: sha256Of(seen) };
}

const readCase = async (api: Call, id: string) =>
  expectStatus(await caseGet(id, api), 200, "Reading the drill's case");

async function knowsCases(api: Call): Promise<boolean> {
  try {
    await caseCounts({ background: true }, api);
    return true;
  } catch (error) {
    if (error instanceof ApiError && [403, 404].includes(error.status)) {
      return false;
    }
    throw error;
  }
}

async function lose({ api }: Suite): Promise<void> {
  const [server] = await serversOf(api, DRILL_WORLD);
  if (server === undefined) throw new Error(`${DRILL_WORLD} runs no server`);
  await awaitRegularSave(api, DRILL_WORLD, PLAYED);
  expectStatus(await serverKill(server.id, api), 202, "Killing the server");
  await worldGone(api, DRILL_WORLD, server.id);
  console.log("Killed the STATIC server after a regular save");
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

/** Its player loses the rank as well; `verify` finds both only if the restore stopped before this. */
async function regret({ api }: Suite): Promise<void> {
  expectStatus(
    await permissionGroupDelete(DRILL, api),
    204,
    "Deleting the drill's rank",
  );
  console.log("Deleted a rank after the time the restore goes back to");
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

async function verify(suite: Suite): Promise<void> {
  const { api, target, state } = suite;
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
  const changed = differences(expected.stored, actual.stored, "stored");
  if (changed.length > 0) {
    throw new Error(`Not as they were:\n${changed.join("\n")}`);
  }
  for (const [group, versions] of Object.entries(expected.templates)) {
    const found = JSON.stringify(actual.templates[group]);
    if (found !== JSON.stringify(versions)) {
      throw new Error(
        `${group}'s templates were ${JSON.stringify(versions)}, now ${found}`,
      );
    }
    for (const version of versions) {
      await expectContent(api, group, version);
    }
  }
  if (expected.evidence !== undefined) {
    await expectEvidence(suite, expected.evidence);
  }
  await awaitRunningGroups(api, Object.keys(expected.templates));
  await expectWorld(suite, expected.worldServer);
  console.log("Everything the snapshot holds is back");
}

/** The STATIC group's world is there on a server that is not [before], whose agent may be the last release's. */
async function expectWorld(
  { api, target }: Suite,
  before: string,
): Promise<void> {
  // An upgrade's rollout may be replacing the server already.
  await awaitFinishedJobs(api);
  const servers = await serversOf(api, DRILL_WORLD);
  const older = (await versionsOf(api, DRILL_WORLD)).map(({ id }) => id);
  const stops = servers.some(({ id }) => id === before);
  if (stops) {
    await stopWorld(api, DRILL_WORLD, before);
  }
  const server = servers.some(({ id }) => id !== before)
    ? await runningServer(api, DRILL_WORLD)
    : await startWorld(api, DRILL_WORLD);
  const found = await onServer(
    target,
    DRILL_WORLD,
    server,
    `cat ${PLAYED_FILE}`,
  );
  if (found !== PLAYED) {
    throw new Error(`${DRILL_WORLD}'s file says "${found}", not "${PLAYED}"`);
  }
  // The file above comes from the volume, which would hide that nobody took the stopped server's save.
  const now = await versionsOf(api, DRILL_WORLD);
  if (stops && now.every(({ id }) => older.includes(id))) {
    throw new Error(`${DRILL_WORLD}'s server stopped without a new version`);
  }
  // Its server would take room from the scenarios'.
  expectStatus(
    await groupDelete(DRILL_WORLD, api),
    202,
    "Deleting the drill's STATIC group",
  );
}

async function versionsOf(
  api: Call,
  group: string,
): Promise<readonly TemplateVersionView[]> {
  const listed = await templateList(group, api);
  return expectStatus(listed, 200, `Listing the templates of ${group}`);
}

async function read(api: Call): Promise<Omit<Snapshot, "worldServer">> {
  const groups = expectStatus(await groupList(api), 200, "Listing the groups");
  const templates: Record<string, readonly TemplateVersionView[]> = {};
  // A STATIC group's versions change while its server runs; `expectWorld` looks at what they hold.
  for (const { id } of groups.filter(({ type }) => type !== "STATIC")) {
    templates[id] = await versionsOf(api, id);
  }
  return {
    templates,
    stored: {
      groups: groups.map(profileRenamed),
      network: expectStatus(await networkGet(api), 200, "Reading the network"),
      permissionGroups: expectStatus(
        await permissionGroupList(api),
        200,
        "Listing the permission groups",
      ),
      // When they left is written down a moment later, and only since releases that know cases, which an upgrade makes up for.
      players: expectStatus(
        await playerKnown({ name: DRILL_PLAYER }, api),
        200,
        "Finding the drill's player",
      ).items.map(({ lastSeenAt: _, ...player }) => player),
      npcs: expectStatus(await npcList({}, api), 200, "Listing the NPCs"),
      // What the built-in ones may do is the release's to change.
      roles: expectStatus(await roleList(api), 200, "Listing the roles").filter(
        ({ builtIn }) => !builtIn,
      ),
      users: expectStatus(await userList({}, api), 200, "Listing the users")
        .items,
      clients: expectStatus(
        await oauthClientList(api),
        200,
        "Listing the machine clients",
      ),
    },
  };
}

/** Until 2.0.0-alpha.12 the proxies' profile named its version; the upgrade moves them (D-0338). */
function profileRenamed(group: GroupView): GroupView {
  const { settings } = group;
  return settings.profileId === "velocity-4.3.0"
    ? {
        ...group,
        version: group.version + 1,
        settings: { ...settings, profileId: "velocity" },
      }
    : group;
}

async function expectContent(
  api: Call,
  group: string,
  version: TemplateVersionView,
): Promise<void> {
  const sha256 = sha256Of(await downloadTemplate(api, group, version.id));
  if (sha256 !== version.sha256) {
    throw new Error(
      `${group}'s template ${version.id} has SHA-256 ${sha256}, not ${version.sha256}`,
    );
  }
}

async function expectEvidence(
  { api, target }: Suite,
  { sha256, ...expected }: Evidence,
): Promise<void> {
  const { id } = expected.case;
  const details = await readCase(api, id);
  const changed = differences(expected, details, "evidence");
  if (changed.length > 0) {
    throw new Error(`The case is not as it was:\n${changed.join("\n")}`);
  }
  for (const file of expected.files) {
    const answer = await viewFile(target, api, id, file.id);
    const found = sha256Of(await bytesOf(answer));
    if (!answer.ok || found !== sha256) {
      throw new Error(
        `The case's picture answers ${answer.status} with SHA-256 ${found}, not ${sha256}`,
      );
    }
  }
}

function sha256Of(content: Uint8Array): string {
  return createHash("sha256").update(content).digest("hex");
}

const COMMANDS = { snapshot, lose, outrun, regret, settle, verify } as const;

if (import.meta.main) {
  const command = Object.keys(COMMANDS).find(
    (name): name is keyof typeof COMMANDS => name === process.argv[2],
  );
  if (command === undefined) {
    throw new Error(`usage: restore.ts <${Object.keys(COMMANDS).join("|")}>`);
  }
  await COMMANDS[command](await suite());
}
