import { fileURLToPath } from 'node:url'
import { defineConfig, loadEnv, type Connect, type Plugin } from 'vite'
import react from '@vitejs/plugin-react'

/**
 * The public home page is its own HTML file (home.html), served at "/" without the app. nginx does the same in the
 * image (docker/nginx.conf); this keeps the development and preview servers in step with it.
 */
function homeAtRoot(): Plugin {
  const rewrite: Connect.NextHandleFunction = (request, _response, next) => {
    const [path, query] = (request.url ?? '').split('?', 2)
    if (path === '/' || path === '/index.html') request.url = `/home.html${query ? `?${query}` : ''}`
    next()
  }
  return {
    name: 'hourforge-home-at-root',
    configureServer: server => {
      server.middlewares.use(rewrite)
    },
    configurePreviewServer: server => {
      server.middlewares.use(rewrite)
    },
  }
}

export default defineConfig(({ mode }) => {
  // Only the public backend address is read. Database and seed secrets are never exposed.
  const env = loadEnv(mode, process.cwd(), 'BACKEND_')
  const proxy = {
    '/api': { target: process.env.BACKEND_URL ?? env.BACKEND_URL ?? 'http://localhost:8080', changeOrigin: true },
  }
  return {
    plugins: [homeAtRoot(), react()],
    build: {
      rollupOptions: {
        input: {
          app: fileURLToPath(new URL('index.html', import.meta.url)),
          home: fileURLToPath(new URL('home.html', import.meta.url)),
        },
      },
    },
    server: { host: '127.0.0.1', port: 5173, strictPort: true, proxy, headers: { 'Referrer-Policy': 'no-referrer' } },
    preview: { host: '127.0.0.1', port: 4173, strictPort: true, proxy, headers: { 'Referrer-Policy': 'no-referrer' } },
  }
})
