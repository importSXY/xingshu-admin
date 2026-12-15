import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'

// 本地联调：/api 反代到 admin-service（默认 8081），可用 VITE_PROXY_TARGET 覆盖
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '')
  return {
    // 部署在子路径时设置 VITE_BASE，如 /mcp-admin/
    base: env.VITE_BASE || '/',
    plugins: [vue()],
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url))
      }
    },
    server: {
      port: 5173,
      proxy: {
        // 必须带尾部斜杠：字符串上下文按前缀匹配，写成 '/api' 会把 SPA 路由 /apidoc 也代理到后端，
        // 刷新该页面就会直接看到后端的 1001 未登录 JSON，而不是 index.html。
        '/api/': {
          target: env.VITE_PROXY_TARGET || 'http://localhost:8081',
          changeOrigin: true
        }
      }
    },
    build: {
      chunkSizeWarningLimit: 2048,
      rollupOptions: {
        output: {
          manualChunks: {
            monaco: ['monaco-editor'],
            echarts: ['echarts'],
            element: ['element-plus', '@element-plus/icons-vue']
          }
        }
      }
    }
  }
})
