import { computed, watch } from 'vue'
import { navStyle, scheme, schemeVars, theme } from '@/stores/ui'
import { hexToRgb, hslToRgb, normalizeHex, rgbToHsl } from '@/utils/color'

/**
 * Logo 跟随配色：把原图（蓝色）按当前配色重新着色。
 * 原图是位图，没法用 CSS 变量直接换色，所以在浏览器里用 canvas 逐像素换：
 *   色相、饱和度换成目标颜色的，明暗层次保留（高光仍是白的，深色部分仍然更深），
 *   并让原图主体蓝色的位置正好落在目标颜色上。
 * 页面里的 logo 用组件 components/ui/BrandLogo.vue；浏览器标签页上的小图标见本文件末尾的 followFavicon。
 */
export const LOGO_FILES = { mark: '/logo-mark.png', hero: '/logo-hero.png' } as const
export type LogoKind = keyof typeof LOGO_FILES
/** 能着色的全部原图：页面里的两张 logo，加上标签页图标 */
const SOURCE_FILES = { ...LOGO_FILES, favicon: '/favicon.png' } as const
type SourceKind = keyof typeof SOURCE_FILES

const vars = computed(() => schemeVars(scheme.value.main, scheme.value.mate))
/** 内容区里的 logo（登录页等）：当前明暗下的主色 */
export const contentTint = computed(() => vars.value[theme.value]['--primary'])
/** 导航栏里的 logo：主色铺底时用导航上的点缀色（搭配色），浅色导航时和内容区一样 */
export const navTint = computed(() => {
  if (navStyle.value !== 'fill') return contentTint.value
  const nav = theme.value === 'dark' ? vars.value.darkNav : vars.value.lightNav
  return normalizeHex(nav['--nav-accent']) || contentTint.value
})

/** 原图主体蓝色的亮度（HSL） */
const REF_L = 0.54
/**
 * 着色后主体颜色允许的亮度范围。目标颜色太深或太浅时收一收，免得整个图标糊成一片。
 * 标签页图标收得更紧：标签栏是深是浅由浏览器决定，和页面的明暗无关，图标得在两种底色上都看得清。
 */
const L_RANGE: Record<SourceKind, [number, number]> = { mark: [0.2, 0.82], hero: [0.2, 0.82], favicon: [0.34, 0.6] }

const sources = new Map<SourceKind, Promise<ImageData>>()
function source(kind: SourceKind): Promise<ImageData> {
  let p = sources.get(kind)
  if (!p) {
    p = new Promise<ImageData>((resolve, reject) => {
      const img = new Image()
      img.onload = () => {
        const c = document.createElement('canvas')
        c.width = img.naturalWidth
        c.height = img.naturalHeight
        const ctx = c.getContext('2d', { willReadFrequently: true })
        if (!ctx) return reject(new Error('canvas unavailable'))
        ctx.drawImage(img, 0, 0)
        try { resolve(ctx.getImageData(0, 0, c.width, c.height)) } catch (e) { reject(e) }
      }
      img.onerror = () => reject(new Error('logo load failed'))
      img.src = SOURCE_FILES[kind]
    })
    sources.set(kind, p)
    p.catch(() => sources.delete(kind))
  }
  return p
}

function recolor(src: ImageData, hex: string, [minL, maxL]: [number, number]): ImageData {
  const [tH, tS, tL] = rgbToHsl(hexToRgb(hex))
  // 目标色相的纯色分量；任意亮度 / 饱和度下的颜色 = m + c * base
  const base = hslToRgb(tH, 1, 0.5).map((v) => v / 255)
  const gamma = Math.log(Math.min(maxL, Math.max(minL, tL))) / Math.log(REF_L)
  const out = new ImageData(src.width, src.height)
  const a = src.data, b = out.data
  for (let i = 0; i < a.length; i += 4) {
    const alpha = a[i + 3]
    if (!alpha) continue
    const r = a[i] / 255, g = a[i + 1] / 255, bl = a[i + 2] / 255
    const max = Math.max(r, g, bl), min = Math.min(r, g, bl)
    const l = (max + min) / 2
    const d = max - min
    const s = d === 0 ? 0 : l > 0.5 ? d / (2 - max - min) : d / (max + min)
    const nl = Math.pow(l, gamma)
    const c = (1 - Math.abs(2 * nl - 1)) * s * tS
    const m = nl - c / 2
    b[i] = (m + c * base[0]) * 255
    b[i + 1] = (m + c * base[1]) * 255
    b[i + 2] = (m + c * base[2]) * 255
    b[i + 3] = alpha
  }
  return out
}

const cache = new Map<string, string>()
/** 着色后的 logo（data URL）；同一种颜色只算一次 */
export async function tintedLogo(kind: SourceKind, hex: string): Promise<string> {
  const key = `${kind}:${hex}`
  const hit = cache.get(key)
  if (hit) return hit
  const src = await source(kind)
  const c = document.createElement('canvas')
  c.width = src.width
  c.height = src.height
  const ctx = c.getContext('2d')
  if (!ctx) throw new Error('canvas unavailable')
  ctx.putImageData(recolor(src, hex, L_RANGE[kind]), 0, 0)
  const url = c.toDataURL('image/png')
  cache.set(key, url)
  // 自己选颜色时会连续算出很多种，只留最近的几张
  if (cache.size > 12) cache.delete(cache.keys().next().value as string)
  return url
}

/** 上次算好的标签页图标存在这里；index.html 里有一小段脚本会在页面一打开就先用上它 */
const FAVICON_KEY = 'cloudai.favicon'

/**
 * 浏览器标签页上的小图标也跟随配色，颜色和内容区的 logo 一致。应用启动时调用一次。
 * 着色不了时保留原来的图标。
 */
export function followFavicon() {
  let seq = 0
  let timer: ReturnType<typeof setTimeout> | undefined
  watch(contentTint, (hex, old) => {
    clearTimeout(timer)
    // 拖动取色器时颜色会连续变化，稍等一下再换
    timer = setTimeout(async () => {
      const mine = ++seq
      try {
        const url = await tintedLogo('favicon', hex)
        if (mine !== seq) return
        // 换一个新的 <link> 而不是只改 href：有些浏览器只在节点变化时才刷新标签页图标
        const link = document.createElement('link')
        link.rel = 'icon'
        link.type = 'image/png'
        link.href = url
        document.querySelectorAll('link[rel~="icon"]').forEach((el) => el.remove())
        document.head.appendChild(link)
        try { localStorage.setItem(FAVICON_KEY, url) } catch { /* 存不下就算了，下次打开重新算 */ }
      } catch { /* 保留原来的图标 */ }
    }, old === undefined ? 0 : 150)
  }, { immediate: true })
}
