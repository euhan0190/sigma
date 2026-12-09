import { readdirSync, existsSync } from 'node:fs'
import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

const root = fileURLToPath(new URL('.', import.meta.url))

/**
 * 멀티 페이지 빌드
 *  - 메인 홈페이지: index.html, pricing.html, support.html, features/*.html (소스: site/)
 *  - 학원관리 앱: app/index.html (소스: src/) → /app/
 * 페이지를 새로 만들면 아래 폴더에 .html 만 두면 자동으로 빌드에 들어간다.
 */
function pages(): Record<string, string> {
  const input: Record<string, string> = {}
  for (const dir of ['', 'features', 'app']) {
    const abs = dir ? `${root}${dir}/` : root
    if (!existsSync(abs)) continue
    for (const f of readdirSync(abs)) {
      if (f.endsWith('.html')) input[`${dir ? dir + '/' : ''}${f.replace(/\.html$/, '')}`] = `${abs}${f}`
    }
  }
  return input
}

// 톰캣(WAR) 배포를 고려해 상대 경로(base: './')와 해시 라우팅을 쓴다.
// 컨텍스트 경로(/sigma 등)가 바뀌어도 빌드를 다시 하지 않아도 된다.
export default defineConfig({
  base: './',
  plugins: [vue()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
      '@site': fileURLToPath(new URL('./site', import.meta.url)),
    },
  },
  server: {
    port: 5173,
    proxy: { '/api': 'http://localhost:8080' },
  },
  build: {
    outDir: 'dist',
    chunkSizeWarningLimit: 900,
    rollupOptions: { input: pages() },
  },
})
