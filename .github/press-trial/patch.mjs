// Has the app's own pages tell the log what happens in them, through a command that exists already.
import { readFileSync, writeFileSync } from "node:fs";

function patch(file, from, to) {
  const text = readFileSync(file, "utf8").replaceAll("\r\n", "\n");
  if (!text.includes(from)) throw new Error(`${file} lacks ${from}`);
  writeFileSync(file, text.replace(from, () => to));
}

patch(
  "apps/desktop/src-tauri/src/commands.rs",
  "pub async fn check_address(address: String) -> Answer<()> {\n",
  `pub async fn check_address(address: String) -> Answer<()> {
    if let Some(what) = address.strip_prefix("trace:") {
        tauri_plugin_log::log::info!("PAGE {what}");
        return Ok(());
    }
`,
);
patch(
  "apps/desktop/src/main.tsx",
  'import "./styles.css";\n',
  `import "./styles.css";
import { invoke } from "@tauri-apps/api/core";
const trace = (what: string) =>
  void invoke("check_address", { address: "trace:" + Math.round(performance.now()) + " " + what }).catch(() => {});
const ids = new WeakMap<Element, number>();
let last = 0;
const named = (it: unknown) => {
  if (!(it instanceof Element)) return String(it);
  if (!ids.has(it)) ids.set(it, ++last);
  return it.tagName + "#" + ids.get(it) + "'" + (it.textContent ?? "").slice(0, 16) + "'";
};
for (const type of ["focusin", "focusout", "pointerdown", "pointerup", "mousedown", "mouseup", "click", "keydown"])
  window.addEventListener(type, (event) =>
    trace(type + " trusted=" + event.isTrusted + " " + named(event.target) + " prevented=" + event.defaultPrevented), true);
for (const type of ["focus", "blur"])
  window.addEventListener(type, (event) => event.target === window && trace("window " + type));
document.addEventListener("visibilitychange", () => trace(document.visibilityState));
const look = (why: string) =>
  trace(why + " buttons=" + [...document.querySelectorAll("button")].map(named).join(",") +
    " active=" + named(document.activeElement) + " ring=" + document.activeElement?.matches(":focus-visible") +
    " hasFocus=" + document.hasFocus());
new MutationObserver(() => look("changed")).observe(document, { childList: true, subtree: true });
setInterval(() => look("alive"), 2000);
`,
);
