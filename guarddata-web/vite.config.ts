import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],

  // 产物挂在 service 的静态资源目录下。沿用 chatdata 的 /app/ 前缀约定——
  // 不设的话 index.html 会去根路径找 assets，表现为**页面白屏、控制台一堆 404**。
  base: '/app/',

  server: {
    // 与 chatdata (5173) / chatdata-identity-web (5273) 都错开，
    // 两个项目要能在同一台机器上同时起
    port: 5373,

    // 开发时把 /api 代理到**网关**（9080），不是直接代理到 service（9081）。
    // 浏览器只跟网关对话：service 不接受浏览器直连，令牌留在网关（BFF）。
    // 直连 service 还绕过了 BFF 会话，表现是"每个请求都 401"。
    proxy: {
      '/api': { target: 'http://127.0.0.1:9080', changeOrigin: true },
    },
  },

  build: {
    // 产物直接落到 service 的静态资源目录，省掉一步拷贝
    outDir: '../guarddata-service/src/main/resources/static/app',
    emptyOutDir: true,
    sourcemap: false,
  },
})
