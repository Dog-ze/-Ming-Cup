import { defineConfig, loadEnv } from 'vite'
import uni from '@dcloudio/vite-plugin-uni'

const backend = { target: 'http://127.0.0.1:8080', changeOrigin: true }
const proxy = { '/api': backend, '/uploads': backend }

export default defineConfig(({ mode }) => {
  const platform = process.env.UNI_PLATFORM
  if (platform && platform !== 'h5' && platform !== 'web') {
    const envDir = process.env.VITE_ROOT_DIR || process.cwd()
    const apiUrl = loadEnv(mode, envDir).VITE_API_BASE_URL?.trim()
    if (!apiUrl || !URL.canParse(apiUrl) || !['http:', 'https:'].includes(new URL(apiUrl).protocol)) {
      throw new Error('App 和小程序需要配置可访问的 HTTP(S) 后端地址 VITE_API_BASE_URL')
    }
  }

  return {
    plugins: [uni()],
    server: { proxy },
    preview: { proxy },
  }
})
