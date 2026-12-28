/**
 * Whether this is the public demo, which runs on made-up data in the browser alone (D-0357). Vite puts MODE in at build
 * time, so production builds drop whatever hangs on it.
 */
export const demoMode = import.meta.env.MODE === "demo";
