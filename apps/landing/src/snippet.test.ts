import assert from "node:assert/strict";
import { test } from "node:test";
import { region } from "./snippet.ts";

const source = `class A {
    //#region first
    void a() {
        b();
    }

    //#endregion
}`;

test("cuts a region out and takes its indentation away", () => {
  assert.deepEqual(region(source, "first"), [
    "void a() {",
    "    b();",
    "}",
    "",
  ]);
});

test("refuses a region that is not there", () => {
  assert.throws(() => region(source, "second"), /no region second/);
});
