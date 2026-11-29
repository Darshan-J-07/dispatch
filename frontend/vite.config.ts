import { defineConfig } from 'vitest/config'
import react from '@vitejs/plugin-react'
import tailwind from '@tailwindcss/vite'

const api = process.env.DISPATCH_API_URL ?? 'http://127.0.0.1:8080'

export default defineConfig({
  plugins: [react(), tailwind()],
  server: { host: '127.0.0.1', proxy: { '/api': api, '/v3/api-docs': api, '/swagger-ui': api } },
  preview: { host: '127.0.0.1', proxy: { '/api': api, '/v3/api-docs': api, '/swagger-ui': api } },
  test: { environment: 'jsdom', setupFiles: ['./src/test-setup.ts'], include: ['src/**/*.test.ts?(x)'] },
})
