import path from 'node:path'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// dev 代理目标：默认直连后端 8080；
// 走 docker compose 时用 VITE_PROXY_TARGET=http://localhost:8082 指向 nginx 网关
// （compose-dev 端口表 D-13：8081 被 nexus 占用改道 8082）
// alias 用 process.cwd（经 new URL/fileURLToPath 在中文路径下解析失败，弃用）
const proxyTarget = process.env.VITE_PROXY_TARGET || 'http://localhost:8080'
const wsTarget = proxyTarget.replace(/^http/, 'ws')

export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: { '@': path.resolve(process.cwd(), 'src') }
  },
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: proxyTarget,
        changeOrigin: true
      },
      '/ws': {
        target: wsTarget,
        ws: true,
        changeOrigin: true
      }
    }
  }
})
