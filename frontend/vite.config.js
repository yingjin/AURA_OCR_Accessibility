import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  build: {
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (id.includes('node_modules/react-dom') || id.includes('node_modules/react/')) {
            return 'react-vendor';
          }
          if (id.includes('node_modules/katex')) {
            return 'katex-vendor';
          }
        },
      },
    },
  },
  server: {
    port: 5173,
    // One backend serves all API routes; proxy each path to the same origin
    proxy: {
      '/api': {
        target: 'http://localhost:8081',
        timeout: 600000, // 10 minutes for long-running operations
      },
      '/login': 'http://localhost:8081',
      '/logout': 'http://localhost:8081',
      '/upload': {
        target: 'http://localhost:8081',
        timeout: 300000, // 5 minutes
      },
      '/uploadSearchablePDF': {
        target: 'http://localhost:8081',
        timeout: 600000, // 10 minutes for multiple file processing
      },
      '/uploadLayoutJson': {
        target: 'http://localhost:8081',
        timeout: 600000, // 10 minutes for multiple file processing
      },
      '/download': 'http://localhost:8081',
      '/getOCR': {
        target: 'http://localhost:8081',
        timeout: 600000, // 10 minutes
      },
      '/getSearchablePDF': {
        target: 'http://localhost:8081',
        timeout: 600000, // 10 minutes
      },
      '/getAzureSearchablePDF': {
        target: 'http://localhost:8081',
        timeout: 600000, // 10 minutes
      },
      '/getLayoutJson': {
        target: 'http://localhost:8081',
        timeout: 600000, // 10 minutes
      },
      '/loadToDB': {
        target: 'http://localhost:8081',
        timeout: 300000, // 5 minutes
      },
    },
  },
});
