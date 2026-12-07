import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'

const backend = process.env.CLOUDAI_BACKEND_URL || 'http://127.0.0.1:8580'

/**
 * 主题设置里的「字号」「圆角」靠这一步生效：构建时把样式里写死的像素值改写成可缩放的形式
 *   font-size: 13px       →  calc(13px * var(--font-scale, 1))
 *   border-radius: 10px   →  calc(10px * var(--radius-scale, 1))   （--radius-* 变量同理）
 * 所有页面（包括以后新写的样式）都自动跟着设置变，源码里照常写像素值即可。
 *   - 圆形 / 胶囊形（50%、≥ 99px）保持不变
 *   - 两个系数由 stores/ui.ts 写到 <html> 上，默认是 1
 *   - 模板里的内联 style 不经过这里：需要跟着缩放时手写 calc(… * var(--font-scale, 1))，
 *     不想被缩放（按像素尺寸算出来的头像文字等）就用内联 style
 */
function scalableUnits() {
  const PX = /(\d*\.?\d+)px/g
  return {
    postcssPlugin: 'cloudai-scalable-units',
    Once(root: any) {
      root.walkDecls((decl: any) => {
        const prop = String(decl.prop).toLowerCase()
        if (prop === 'font-size') {
          decl.value = decl.value.replace(PX, (_: string, n: string) => `calc(${n}px * var(--font-scale, 1))`)
        } else if (/^border(-[a-z]+)*-radius$/.test(prop) || /^--radius(-[a-z]+)?$/.test(prop)) {
          decl.value = decl.value.replace(PX, (m: string, n: string) => (Number(n) >= 99 ? m : `calc(${n}px * var(--radius-scale, 1))`))
        }
      })
    },
  }
}

export default defineConfig({
  plugins: [vue()],
  css: {
    postcss: { plugins: [scalableUnits()] },
  },
  resolve: {
    alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) },
  },
  server: {
    port: Number(process.env.CLOUDAI_WEB_PORT || 5573),
    host: '0.0.0.0',
    proxy: {
      '/api': { target: backend, changeOrigin: true, ws: false },
    },
  },
})
