import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// Tauri expects a fixed port and ignores the src-tauri folder for HMR.
const host = process.env.TAURI_DEV_HOST;

export default defineConfig({
  // Goes with every timing, to tell one build's from another's.
  define: { __BUILD__: JSON.stringify(new Date().toISOString().slice(0, 16)) },
  plugins: [react()],
  clearScreen: false,
  server: {
    port: 1430,
    strictPort: true,
    host: host || false,
    // GEORGE_TUNNEL=1: the web app's design seen through a Cloudflare quick tunnel, with
    // its changes coming in live over the tunnel's own HTTPS port.
    allowedHosts: process.env.GEORGE_TUNNEL ? [".trycloudflare.com"] : undefined,
    hmr: host
      ? { protocol: "ws", host, port: 1431 }
      : process.env.GEORGE_TUNNEL
        ? { clientPort: 443 }
        : undefined,
    watch: {
      ignored: ["**/src-tauri/**"],
    },
  },
  // Produce assets that work inside the Tauri webview.
  build: {
    target: "es2021",
    minify: process.env.TAURI_ENV_DEBUG ? false : "esbuild",
    sourcemap: !!process.env.TAURI_ENV_DEBUG,
    // The app's window, and the web app phones open over Tailscale (see web.rs).
    rollupOptions: { input: { main: "index.html", pwa: "pwa.html" } },
  },
});
