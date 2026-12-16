import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { readdirSync, readFileSync } from 'node:fs'
import { fileURLToPath, URL } from 'node:url'

// pdf.js 在阅读过程中按固定文件名加载 CMap、标准字体和图像解码器。
function pdfAssets() {
  const files = new Map()
  for (const dir of ['cmaps','standard_fonts','wasm']) {
    const base = new URL('./node_modules/pdfjs-dist/' + dir + '/', import.meta.url)
    for (const name of readdirSync(base)) files.set('/pdf-assets/'+dir+'/'+name, new URL(name,base))
  }
  return {
    name: 'pdf-reader-assets',
    configureServer(server) {
      server.middlewares.use((req,res,next) => {
        const file = files.get(req.url?.split('?')[0])
        if (!file) return next()
        res.setHeader('Content-Type',file.pathname.endsWith('.wasm') ? 'application/wasm' : 'application/octet-stream')
        res.end(readFileSync(file))
      })
    },
    generateBundle() {
      for (const [name,file] of files) this.emitFile({type:'asset',fileName:name.slice(1),source:readFileSync(file)})
    }
  }
}

export default defineConfig({
  cacheDir: process.env.VITE_CACHE_DIR,
  plugins: [vue(), pdfAssets()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    }
  },
  build: {
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (id.includes('/node_modules/zrender/')) return 'vendor-zrender'
          if (id.includes('/node_modules/echarts/') || id.includes('/node_modules/vue-echarts/')) {
            return 'vendor-echarts'
          }
          if (
            id.includes('/node_modules/vue/') ||
            id.includes('/node_modules/vue-router/') ||
            id.includes('/node_modules/pinia/')
          ) {
            return 'vendor-vue'
          }
        }
      }
    }
  },
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: process.env.VITE_API_PROXY_TARGET || 'http://localhost:8124',
        changeOrigin: true,
        ws: true
      }
    }
  }
})
