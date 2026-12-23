import tailwindcss from '@tailwindcss/vite';
import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

export default defineConfig({
  plugins: [react(), tailwindcss()],
  server: {
    port: 5173,
    // In development the backend runs on :8080; in Docker, Nginx proxies /api instead.
    proxy: {
      '/api': 'http://localhost:8080',
    },
  },
});
