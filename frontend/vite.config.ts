import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
import { fileURLToPath } from 'node:url';

// The backend serves at the root -- the specs' `servers: [.../v1]` block describes an
// intended production URL, not this app. In dev we proxy so the browser stays
// same-origin: the platform has NO CORS configuration anywhere, so a cross-origin
// XHR to :8080 would be blocked outright.
const BACKEND = process.env.VITE_PROXY_TARGET ?? 'http://localhost:8080';

export default defineConfig({
  plugins: [react(), tailwindcss()],
  resolve: {
    alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) },
  },
  server: {
    port: 5173,
    strictPort: true, // the sign-in client's redirect address is pinned to 5173
    proxy: {
      '/api': {
        target: BACKEND,
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/api/, ''),
      },
      // Our own sign-in (2026-12-01, .scratch/own-java-login): the backend serves the sign-in pages and the OAuth
      // endpoints on the console's own address. The browser's Host is KEPT (changeOrigin false) so every address the
      // backend builds is this one, and X-Forwarded-* say so; Caddy forwards the same paths on the server.
      ...Object.fromEntries(
        ['/oauth2', '/.well-known', '/connect', '/userinfo', '/login'].map((path) => [
          path,
          { target: BACKEND, changeOrigin: false, xfwd: true },
        ]),
      ),
    },
  },
  build: {
    rolldownOptions: {
      output: {
        // React in a chunk of its own (2026-12-17). Left to the bundler, React landed in a shared feature chunk
        // (PageHeader) that the entry chunk imports while that chunk imports the entry back: a cycle that worked only
        // by the order the two happened to evaluate in. Adding the education screens' imports changed that order and
        // the built console rendered nothing ("Cannot read properties of null (reading 'useMemo')"). A chunk that
        // imports nothing cannot be caught half-loaded.
        codeSplitting: {
          groups: [{ name: 'react', test: /[\\/]node_modules[\\/](react|react-dom|scheduler)[\\/]/ }],
        },
      },
    },
  },
  test: {
    environment: 'jsdom',
    globals: true,
    setupFiles: ['./src/test/setup.ts'],
    include: ['src/**/*.{test,spec}.{ts,tsx}'],
    css: false,
  },
});
