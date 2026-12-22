import { defineConfig } from 'vite';
import vue from '@vitejs/plugin-vue';
import tailwindcss from '@tailwindcss/vite';

export default defineConfig({
  plugins: [vue(), tailwindcss()],
  server: {
    port: 5174,
    proxy: {
      '/v1': 'http://localhost:8081',
      '/health': 'http://localhost:8081',
      '/docs': 'http://localhost:8081',
    },
  },
});
