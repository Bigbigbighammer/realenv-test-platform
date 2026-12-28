import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [
    vue(),
    {
      name: 'local-workbench',
      configureServer(server) {
        server.middlewares.use((req, res, next) => {
          if (req.url.startsWith('/api/')) {
            const origin = req.headers.origin
            if (
              !process.env.REALENV_USER_TOKEN ||
              req.headers.host !== '127.0.0.1:15173' ||
              (origin && origin !== 'http://127.0.0.1:15173') ||
              req.headers['x-realenv'] !== 'workbench'
            ) {
              res.writeHead(403).end()
              return
            }
          }
          next()
        })
      },
    },
  ],
  server: {
    host: '127.0.0.1',
    port: 15173,
    strictPort: true,
    cors: false,
    fs: { allow: ['.', '../samples'] },
    proxy: {
      '/api/': {
        target: 'http://127.0.0.1:18080',
        headers: { Authorization: 'Bearer ' + process.env.REALENV_USER_TOKEN },
      },
    },
  },
})
