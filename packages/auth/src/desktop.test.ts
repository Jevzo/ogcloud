import assert from "node:assert/strict";
import { test } from "node:test";
import {
  type DesktopBridge,
  DesktopFailure,
  DesktopLogin,
  type DesktopRefusal,
} from "./desktop.ts";
import { SignInRequired, TokenRequestFailed, Unreachable } from "./errors.ts";

const ORIGIN = "https://cloud.example";

function loginOver(bridge: Partial<DesktopBridge>): DesktopLogin {
  const missing = () => Promise.reject(new Error("not expected"));
  return new DesktopLogin(
    {
      accessToken: missing,
      forgetAccessToken: missing,
      signIn: missing,
      signOut: missing,
      close: missing,
      guardClose: () => () => {},
      onVisit: () => () => {},
      showNetworks: missing,
      ...bridge,
    },
    ORIGIN,
  );
}

const refusing = (refusal: DesktopRefusal) =>
  loginOver({ accessToken: () => Promise.reject(refusal) }).accessToken();

test("a forgotten token is gone before the next one is asked for", async () => {
  const calls: string[] = [];
  let forgotten = () => {};
  const login = loginOver({
    forgetAccessToken: (refused) => {
      calls.push(`forget ${refused}`);
      return new Promise((resolve) => {
        forgotten = resolve;
      });
    },
    accessToken: async () => {
      calls.push("token");
      return "access-2";
    },
  });

  login.forgetAccessToken("access-1");
  const token = login.accessToken();
  await Promise.resolve();
  assert.deepEqual(calls, ["forget access-1"]);
  forgotten();

  assert.equal(await token, "access-2");
});

test("signing in and out say where the page goes next", async () => {
  const login = loginOver({ signIn: async () => {}, signOut: async () => {} });

  assert.equal(
    (await login.beginSignIn("/groups?type=PROXY")).href,
    `${ORIGIN}/groups?type=PROXY`,
  );
  assert.equal((await login.signOut()).href, `${ORIGIN}/`);
});

test("the app's refusals become the errors the pages know", async () => {
  await assert.rejects(
    refusing({ kind: "signInRequired", message: "there is no login" }),
    new SignInRequired("there is no login"),
  );
  await assert.rejects(
    refusing({ kind: "unreachable", message: "-", path: "/oauth2/token" }),
    new Unreachable("/oauth2/token"),
  );
  await assert.rejects(
    refusing({
      kind: "failed",
      message: "-",
      path: "/oauth2/token",
      status: 429,
    }),
    new TokenRequestFailed("/oauth2/token", 429),
  );
});

test("a refusal of a kind this page does not know keeps its words", async () => {
  const refusal = { kind: "fromTheFuture", message: "something new" };
  await assert.rejects(refusing(refusal), new DesktopFailure(refusal));
});
