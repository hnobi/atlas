import react from '@vitejs/plugin-react'
import { defineConfig } from 'vitest/config'

const server = 'http://localhost:8080'

export default defineConfig({
  plugins: [react()],
  // Everything is a file of its own, because the server's content policy allows no inline code.
  build: { assetsInlineLimit: 0 },
  server: {
    host: 'localhost',
    proxy: Object.fromEntries(['/v1', '/oauth2', '/login', '/logout'].map((path) => [path, server])),
  },
  test: { environment: 'jsdom', include: ['src/**/*.test.{ts,tsx}'], restoreMocks: true },
})
