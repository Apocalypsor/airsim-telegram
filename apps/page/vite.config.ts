import tailwindcss from "@tailwindcss/vite";
import { tanstackRouter } from "@tanstack/router-plugin/vite";
import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

const server = "http://127.0.0.1:8787";

export default defineConfig({
  plugins: [
    tanstackRouter({ target: "react", quoteStyle: "double", semicolons: true }),
    react(),
    tailwindcss(),
  ],
  resolve: { tsconfigPaths: true },
  build: {
    outDir: "dist",
    target: "es2022",
    rolldownOptions: { input: ["index.html", "pair.html"] },
  },
  server: {
    port: 5173,
    proxy: { "/api": { target: server, ws: true } },
  },
});
