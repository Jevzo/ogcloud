import { createHash, randomBytes } from "node:crypto";
import { readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import {
  type Call,
  type GroupView,
  getTemplateDownloadUrl,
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
  setupStatus,
  type TemplateVersionView,
  templateList,
  templatePromote,
  templateUpload,
  userCreate,
  userList,
} from "@ogcloud/api-client";
import { anonymous, as, expectStatus } from "./api.ts";
import { join as joinAs, leave } from "./bots.ts";
import { differences } from "./differences.ts";
import { signIn } from "./login.ts";
import { OVERWORLD } from "./npcs.ts";
import { awaitRunningGroups, GROUPS } from "./seed.ts";
import { onlinePlayer, type Suite, suite } from "./suite.ts";
import { tarGz } from "./tar.ts";
import { eventually } from "./wait.ts";

// The restore drill (T-0607): `snapshot` records what a backup must bring back and `verify` checks a restored cluster, as
// after an upgrade. In between, `outrun` gives the lobby a template too late for the templates' copy, but not for the
// database's, `regret` changes what a restore to an earlier time leaves out, and `settle` waits until the restored lobby
// is back on the older template (D-0336).

type Templates = Readonly<Record<string, readonly TemplateVersionView[]>>;

interface Snapshot {
  /** Each group's template versions, which must come back with the same ids and contents. */
  readonly templates: Templates;
  /** What the network's owner set up, as the API shows it. */
  readonly stored: Readonly<Record<string, unknown>>;
}

const FILE = "restore.json";

/** One of each kind of thing the seed makes none of. */
const DRILL = "drill";
const DRILL_PLAYER = "DrillPlayer";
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
  await setUp(suite);
  const taken = await read(api);
  await writeFile(
    join(target.stateDir, FILE),
    `${JSON.stringify(taken, null, 2)}\n`,
    { mode: 0o600 },
  );
  console.log(
    `Recorded ${Object.keys(taken.templates).length} groups and the network's settings, ranks, NPCs and users`,
  );
}

/** A rank with a player who holds it, a role with a user who has it, and an NPC. */
async function setUp({ api, target, state }: Suite): Promise<void> {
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
  await awaitRunningGroups(api, Object.keys(expected.templates));
  console.log("Everything the snapshot holds is back");
}

async function read(api: Call): Promise<Snapshot> {
  const groups = expectStatus(await groupList(api), 200, "Listing the groups");
  const templates: Record<string, readonly TemplateVersionView[]> = {};
  for (const { id } of groups) {
    templates[id] = expectStatus(
      await templateList(id, api),
      200,
      `Listing the templates of ${id}`,
    );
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
      players: expectStatus(
        await playerKnown({ name: DRILL_PLAYER }, api),
        200,
        "Finding the drill's player",
      ).items,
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
    ? { ...group, settings: { ...settings, profileId: "velocity" } }
    : group;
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

const COMMANDS = { snapshot, outrun, regret, settle, verify } as const;

if (import.meta.main) {
  const command = Object.keys(COMMANDS).find(
    (name): name is keyof typeof COMMANDS => name === process.argv[2],
  );
  if (command === undefined) {
    throw new Error(`usage: restore.ts <${Object.keys(COMMANDS).join("|")}>`);
  }
  await COMMANDS[command](await suite());
}
