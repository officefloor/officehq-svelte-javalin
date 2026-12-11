import { defineConfig } from 'vite';
import { svelte } from '@sveltejs/vite-plugin-svelte';

// Build the SPA into the server's static resources so the one jar serves it.
// emptyOutDir:false because outDir is outside the vite project root (avoids deleting sibling files).
export default defineConfig({
  plugins: [svelte()],
  build: {
    outDir: '../resources/static',
    emptyOutDir: false,
  },
});
