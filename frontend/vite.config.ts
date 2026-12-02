import { fileURLToPath } from 'node:url'
import { defineConfig, loadEnv, type Connect, type Plugin } from 'vite'
import react from '@vitejs/plugin-react'
import { publicHtml } from './public-html.ts'

/**
 * The dev server localizes the shared home template at both addresses. Preview and nginx serve the generated files.
 */
function homeAtRoot(): Plugin {
  const rewrite =
    (preview: boolean): Connect.NextHandleFunction =>
    (request, _response, next) => {
      const [path, query] = (request.url ?? '').split('?', 2)
      const english = /^\/en\/?$/.test(path)
      if (path !== '/' && path !== '/index.html' && !english) return next()
      const page = english && preview ? '/home-en.html' : '/home.html'
      request.url = `${page}${query ? `?${query}` : ''}`
      next()
    }
  return {
    name: 'hourforge-home-at-root',
    configureServer: server => {
      server.middlewares.use(rewrite(false))
    },
    configurePreviewServer: server => {
      server.middlewares.use(rewrite(true))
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
    plugins: [homeAtRoot(), publicHtml(), react()],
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
