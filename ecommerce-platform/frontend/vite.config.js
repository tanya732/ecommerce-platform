import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    // Proxy API calls to the backend so the browser sees a single origin in
    // dev and we avoid CORS entirely from the frontend's perspective.
    proxy: {
      '/api': 'http://localhost:8080',
    },
  },
})
