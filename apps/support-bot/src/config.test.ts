import assert from "node:assert/strict";
import { test } from "node:test";
import { readConfig } from "./config.ts";

const env = {
  DISCORD_TOKEN_FILE: "/token",
  DISCORD_GUILD_ID: "1",
  DOCS_TEXTS_URL: "https://docs.example.com/texts.json",
  HEALTH_PORT: "8080",
};

test("the token comes from the file the environment names", () => {
  const config = readConfig(env, (path) => `${path}\n`);
  assert.equal(config.token, "/token");
  assert.equal(config.healthPort, 8080);
});

test("what is missing is named", () => {
  assert.throws(
    () => readConfig({ ...env, DISCORD_GUILD_ID: " " }, () => "x"),
    /DISCORD_GUILD_ID is not set/,
  );
  assert.throws(() => readConfig(env, () => "\n"), /DISCORD_TOKEN_FILE/);
});
