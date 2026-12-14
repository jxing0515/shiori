import { defineConfig, type Plugin } from 'vite'
import react from '@vitejs/plugin-react'

/**
 * 生产构建注入严格 CSP；开发服务器（vite dev）不注入，
 * 否则 HMR 的 WebSocket 与 react-refresh 的内联脚本会被 CSP 拦掉。
 *
 * 阶段 2-B 起，desktop-shell 在启动时把这条 meta 改写成
 * `connect-src http://127.0.0.1:<真实端口>` / `img-src … http://127.0.0.1:<真实端口>`
 * （端口来自 JVM stdout 握手，见 desktop-shell/main.js 的 prepareAppHtml）。
 * 这里的 `connect-src 'none'` 是「直接用浏览器打开 dist/index.html」时的兜底策略：
 * 没有外壳就没有引擎端口，页面会显示「请在外壳中运行」，而不是偷偷放行任意本地端口。
 */
const CSP = [
  "default-src 'self'",
  "img-src 'self' data:",
  "style-src 'self' 'unsafe-inline'",
  "script-src 'self'",
  "connect-src 'none'",
  "font-src 'self'",
  "object-src 'none'",
  "base-uri 'none'",
  "form-action 'none'",
  "frame-src 'none'",
].join('; ')

function productionCsp(): Plugin {
  return {
    name: 'shiori-production-csp',
    apply: 'build',
    transformIndexHtml(html) {
      return {
        html,
        tags: [
          {
            tag: 'meta',
            attrs: { 'http-equiv': 'Content-Security-Policy', content: CSP },
            injectTo: 'head-prepend',
          },
        ],
      }
    },
  }
}

export default defineConfig({
  base: './',
  plugins: [react(), productionCsp()],
  build: {
    outDir: 'dist',
    emptyOutDir: true,
    // 方便在迷你窗口里人眼核对：不压缩到不可读
    sourcemap: false,
    target: 'chrome130',
  },
  server: {
    host: '127.0.0.1',
    port: 5173,
    strictPort: true,
  },
})
