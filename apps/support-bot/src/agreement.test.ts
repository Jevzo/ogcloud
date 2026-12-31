import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { beforeEach, test } from "node:test";
import {
  type Acceptance,
  type Agreement,
  type AgreementDesk,
  type AgreementStore,
  agreementText,
  Contributors,
  githubName,
  maxAcceptancesAnHour,
  type NewAgreement,
  shortHash,
} from "./agreement.ts";

const text = agreementText(
  readFileSync(new URL("../agreement.md", import.meta.url), "utf8"),
);
const accounts = new Map([
  ["rita", { id: 7, name: "Rita" }],
  ["thorsten", { id: 8, name: "Thorsten" }],
]);
const rita: Acceptance = {
  discordId: "1",
  discordName: "redstonerita",
  realName: " Rita Example ",
  github: "https://github.com/rita",
  shown: shortHash(text.sha256),
};

class FakeStore implements AgreementStore {
  all: Agreement[] = [];

  async save(given: NewAgreement) {
    const agreement: Agreement = {
      ...given,
      id: this.all.length + 1,
      version: text.version,
      textSha256: text.sha256,
      messageId: undefined,
    };
    this.all.push(agreement);
    return agreement;
  }
  async posted(id: number, messageId: string) {
    this.all = this.all.map((one) =>
      one.id === id ? { ...one, messageId } : one,
    );
  }
  async ofDiscordUser(discordId: string) {
    return this.all.findLast((one) => one.discordId === discordId);
  }
  async ofGithubUser(githubId: number) {
    return this.all.filter((one) => one.githubId === githubId).toReversed();
  }
}

class FakeDesk implements AgreementDesk {
  posts: number[] = [];
  roles: string[] = [];
  rolesFail = false;

  async post({ id }: Agreement) {
    this.posts.push(id);
    return `post-${id}`;
  }
  async giveRole(discordId: string) {
    if (this.rolesFail) throw new Error("the role stands above mine");
    this.roles.push(discordId);
  }
}

let store: FakeStore;
let desk: FakeDesk;
let contributors: Contributors;

beforeEach(() => {
  store = new FakeStore();
  desk = new FakeDesk();
  contributors = new Contributors(
    text,
    store,
    desk,
    async (name) => accounts.get(name.toLowerCase()),
    () => new Date(0),
    () => {},
  );
});

test("the text names its version and fits into a message", () => {
  assert.equal(text.version, 1);
  assert.ok(text.text.length <= 4096);
  assert.throws(() => agreementText("# Something else"));
});

test("whoever accepts is saved with GitHub's own name, posted, and gets the role", async () => {
  const accepted = await contributors.accept(rita);

  assert.ok(accepted.kind === "accepted" && accepted.complete);
  const [saved] = store.all;
  assert.equal(saved?.realName, "Rita Example");
  assert.equal(saved?.githubName, "Rita");
  assert.equal(saved?.messageId, "post-1");
  assert.deepEqual(desk.roles, ["1"]);
});

test("an account GitHub does not know saves nothing", async () => {
  const accepted = await contributors.accept({ ...rita, github: "nobody" });

  assert.equal(accepted.kind, "no-such-account");
  assert.deepEqual(store.all, []);
});

test("whoever named an account first keeps nobody from naming it too", async () => {
  await contributors.accept({ ...rita, discordId: "2" });

  assert.equal((await contributors.accept(rita)).kind, "accepted");

  assert.deepEqual(
    (await contributors.ofGithubAccount("rita")).map(({ id }) => id),
    [2, 1],
  );
});

test("the same once more changes nothing", async () => {
  await contributors.accept(rita);
  const again = await contributors.accept(rita);

  assert.ok(again.kind === "accepted" && again.agreement.id === 1);
  assert.equal(store.all.length, 1);
});

test("nobody accepts a text they were not shown, or without a name", async () => {
  assert.equal(
    (await contributors.accept({ ...rita, shown: "of version 0" })).kind,
    "other-text",
  );
  assert.equal(
    (await contributors.accept({ ...rita, realName: "    " })).kind,
    "no-name",
  );
  assert.deepEqual(store.all, []);
});

test("nobody uses up what GitHub answers", async () => {
  const wrong = { ...rita, github: "nobody" };
  for (let count = 0; count < maxAcceptancesAnHour; count++)
    await contributors.accept(wrong);

  assert.equal((await contributors.accept(rita)).kind, "too-fast");
  assert.equal(
    (await contributors.accept({ ...rita, discordId: "2" })).kind,
    "accepted",
  );
});

test("what is missing after accepting is made up for later, and nothing twice", async () => {
  desk.rolesFail = true;
  const accepted = await contributors.accept(rita);
  assert.ok(accepted.kind === "accepted" && !accepted.complete);

  desk.rolesFail = false;
  await contributors.acceptedBy("1");

  assert.deepEqual(desk.posts, [1]);
  assert.deepEqual(desk.roles, ["1"]);
  assert.equal(await contributors.acceptedBy("2"), undefined);
});

test("a changed account counts from the next acceptance on", async () => {
  await contributors.accept(rita);
  await contributors.accept({ ...rita, github: "@thorsten" });

  assert.equal((await contributors.acceptedBy("1"))?.githubName, "Thorsten");
  assert.equal((await contributors.ofGithubAccount("rita")).length, 1);
  assert.deepEqual(await contributors.ofGithubAccount("nobody"), []);
});

test("a name at GitHub is read out of what people paste", () => {
  for (const typed of [
    "rita",
    " @rita ",
    "github.com/rita",
    "https://www.github.com/rita/ogcloud?tab=readme",
  ])
    assert.equal(githubName(typed), "rita");
});
