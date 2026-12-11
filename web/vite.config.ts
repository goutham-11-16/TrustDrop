import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

const LIVE_BACKEND = 'https://3000-agrfsfzpytccx5pfvelbqk77cu.instabox.tech';

export default defineConfig({
  plugins: [react()],
  base: './',
  server: {
    port: 5173,
    proxy: {
      '/api/v1': {
        target: LIVE_BACKEND,
        changeOrigin: true,
        secure: true,
      },
      '/ws': {
        target: LIVE_BACKEND,
        ws: true,
        changeOrigin: true,
        secure: true,
      },
    },
  },
  build: {
    outDir: 'dist',
    sourcemap: false,
  },
});
