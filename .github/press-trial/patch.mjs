// Has the app's own pages note what a press does, without a word to the app, and show it when nothing came of it.
import { readFileSync, writeFileSync } from "node:fs";

function patch(file, from, to) {
  const text = readFileSync(file, "utf8").replaceAll("\r\n", "\n");
  if (!text.includes(from)) throw new Error(`${file} lacks ${from}`);
  writeFileSync(file, text.replace(from, () => to));
}

patch(
  "apps/desktop/src/main.tsx",
  'import "./styles.css";\n',
  `import "./styles.css";
import { invoke } from "@tauri-apps/api/core";
const notes: string[] = [];
const note = (what: string) => {
  notes.push(new Date().toISOString().slice(11, 23) + " " + what);
};
note("page loaded " + location.hash + " hasFocus=" + document.hasFocus());
const named = (it: unknown) =>
  it instanceof Element ? it.tagName + "'" + (it.textContent ?? "").trim().slice(0, 12) + "'" : String(it);
let pressed = false;
for (const type of ["focusin", "focusout", "pointerdown", "pointerup", "mousedown", "mouseup", "click", "keydown"])
  window.addEventListener(type, (event) => {
    note(type + " " + named(event.target));
    if (!pressed && named(event.target).includes("Update")) {
      pressed = true;
      setTimeout(() => {
        note("asking the app for its version");
        invoke("newer_version").then((it) => note("it says " + JSON.stringify(it)), (why) => note("refused " + why));
      }, 30_000);
      setTimeout(show, 40_000);
    }
  }, true);
for (const type of ["focus", "blur"])
  window.addEventListener(type, (event) => event.target === window && note("window " + type));
document.addEventListener("visibilitychange", () => note(document.visibilityState));
const fetched = window.fetch;
let calls = 0;
window.fetch = (...asked) => {
  const call = ++calls;
  const url = String(asked[0] instanceof Request ? asked[0].url : asked[0]);
  note("fetch " + call + " " + url);
  const answer = fetched(...asked);
  answer.then((it) => note("fetch " + call + " answered " + it.status), (why) => note("fetch " + call + " failed " + why));
  return answer;
};
for (const type of ["error", "unhandledrejection"])
  window.addEventListener(type, (event) =>
    note(type + " " + ("reason" in event ? event.reason : (event as ErrorEvent).message)));
function show() {
  const page = document.createElement("pre");
  Object.assign(page.style, { position: "fixed", inset: "64px 0 0 0", margin: "0", padding: "4px", zIndex: "9999",
    background: "white", color: "black", font: "10px/12px monospace", whiteSpace: "pre-wrap" });
  page.textContent = notes.slice(-45).join("\\n");
  document.body.append(page);
}
`,
);
