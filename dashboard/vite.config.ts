import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

// The app serves the built page itself, so there is nothing else to deploy.
export default defineConfig({
  plugins: [react()],
  build: { outDir: "../src/main/resources/static", emptyOutDir: true },
});
