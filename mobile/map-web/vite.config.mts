import { fileURLToPath } from 'node:url';

import { defineConfig } from 'vite';
import { viteSingleFile } from 'vite-plugin-singlefile';

const root = fileURLToPath(new URL('.', import.meta.url));
// The built page is an app asset (see src/features/map/mapPage.ts), not part of the JS bundle:
// Metro serves it as a file without transforming it, and the app caches it by hash.
const outDir = fileURLToPath(new URL('../assets/map', import.meta.url));

export default defineConfig({
  root,
  base: './',
  // The 3D model is imported with `?inline` and ends up base64 in the page.
  assetsInclude: ['**/*.glb'],
  plugins: [viteSingleFile()],
  build: { outDir, emptyOutDir: true, target: 'es2020' },
});
