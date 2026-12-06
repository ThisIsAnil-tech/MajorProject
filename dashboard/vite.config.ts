import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

// In development the backend runs on :8000; the dev server proxies /api (HTTP and
// WebSocket) so the browser sees one origin and no CORS setup is needed.
const backend = process.env.GT_BACKEND_URL ?? "http://127.0.0.1:8000";

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: { "/api": { target: backend, ws: true, changeOrigin: true } },
  },
  preview: {
    port: 4173,
    proxy: { "/api": { target: backend, ws: true, changeOrigin: true } },
  },
});
