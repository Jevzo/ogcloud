import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { tarGz } from "../tar.ts";

test("tar reads the archive back with every file", () => {
  const dir = mkdtempSync(join(tmpdir(), "ogcloud-tar-"));
  writeFileSync(
    join(dir, "template.tar.gz"),
    tarGz({
      "server.properties": "motd=e2e\n",
      "plugins/marker.txt": "x".repeat(600),
    }),
  );

  // It runs in the folder, since a tar like Git Bash's takes the "C:" of a path for another computer.
  const tar = (flags: string) =>
    execFileSync("tar", [flags, "template.tar.gz"], {
      cwd: dir,
      encoding: "utf8",
    });
  assert.deepEqual(tar("-tzf").trim().split("\n").sort(), [
    "plugins/marker.txt",
    "server.properties",
  ]);
  tar("-xzf");
  assert.equal(
    readFileSync(join(dir, "server.properties"), "utf8"),
    "motd=e2e\n",
  );
  assert.equal(
    readFileSync(join(dir, "plugins/marker.txt"), "utf8").length,
    600,
  );
});
