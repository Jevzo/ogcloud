// @ts-check
// Gives a network's window the zoom keys of a browser, which Windows brings itself.
(() => {
  const STEP = 0.2;
  /** @type {Record<string, number>} */
  const STEPS = { "-": -STEP, "+": STEP, "=": STEP };
  const command = navigator.platform.startsWith("Mac") ? "metaKey" : "ctrlKey";
  let level = 1;

  /** @param {number} wanted */
  const zoom = async (wanted) => {
    // @ts-expect-error Tauri puts it there and has no type for it.
    level = await window.__TAURI_INTERNALS__.invoke("zoom", { level: wanted });
  };

  window.addEventListener("keydown", (event) => {
    if (!event[command]) return;
    const step = STEPS[event.key];
    if (event.key === "0") zoom(1);
    else if (step !== undefined) zoom(level + step);
  });

  // The wheel with Ctrl held, and two fingers moving apart on a Mac's trackpad.
  window.addEventListener(
    "wheel",
    (event) => {
      if (!event.ctrlKey) return;
      event.preventDefault();
      zoom(level + (event.deltaY < 0 ? STEP : -STEP));
    },
    { passive: false },
  );
})();
