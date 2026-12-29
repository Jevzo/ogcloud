import { thirdParty } from "@ogcloud/ui/third-party";
import tailwindcss from "@tailwindcss/vite";
import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

/** Named in src-tauri/tauri.conf.json too, which opens it while developing; the dashboard's dev server has 5173. */
const DEV_PORT = 5183;

export default defineConfig({
  plugins: [react(), tailwindcss(), thirdParty()],
  publicDir: false,
  server: { port: DEV_PORT, strictPort: true },
  // Cargo's output below src-tauri changes all the time and is no page.
  optimizeDeps: { entries: ["index.html"] },
});
