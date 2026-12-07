import { computed, ref, watch } from 'vue'
import {
  BLACK, WHITE, contrast, ensureContrast, hexToRgb, hslToRgb, luminance, mix, normalizeHex, rgbList, rgbToHex, rgbToHsl, type RGB,
} from '@/utils/color'

/**
 * 主题设置（先存在当前浏览器，登录后跟着账号走，见 stores/uiSync.ts）：
 *   - 外观：系统 / 浅色 / 深色
 *   - 配色：每组两个颜色 —— 主色（导航铺底、按钮、选中态）和搭配色（主色之上的选中项、点缀、渐变）
 *   - 导航栏：主色铺底 / 浅色
 *   - 导航位置：侧边 / 顶部
 *   - 字号、字体、圆角
 */
export type ThemeMode = 'light' | 'dark' | 'system'
export type NavPosition = 'side' | 'top'
export type NavStyle = 'fill' | 'light'
export interface Scheme { key: string; name: string; main: string; mate: string; mainName: string; mateName: string }
export interface FontSizeOption { key: string; label: string; px: number }
export interface FontOption { key: string; label: string; families: string[] }
export interface RadiusOption { key: string; label: string; scale: number }

const KEY = 'cloudai.theme'
const SCHEME_KEY = 'cloudai.scheme'
const NAV_STYLE_KEY = 'cloudai.navStyle'
const NAV_KEY = 'cloudai.nav'
const FONT_SIZE_KEY = 'cloudai.fontSize'
const FONT_KEY = 'cloudai.font'
const RADIUS_KEY = 'cloudai.radius'
const LEGACY_ACCENT_KEY = 'cloudai.accent'

/**
 * 内置配色（主色 · 搭配色）：每组只有两种颜色，页面整体不出现第三种。
 * 取自 Behance「Web 设计」领域按赞赏数排序（本月，2026-12 查看）的前 10 个项目，
 * 各取封面里最主要的两种颜色，顺序即榜单顺序。之后按使用反馈调过两处：
 *   - royal 原来是宝蓝 #2a66e8 配晴空蓝 #b7d6fa，铺满导航时太亮，换成了更柔和的一组蓝；
 *     key 没有改，已经选了这一组的人不用重选。
 *   - 群青 · 雾白（ultramarine）已去掉；之前选了它的会回到默认配色。
 */
export const SCHEMES: Scheme[] = [
  { key: 'forest', name: '森绿 · 嫩芽绿', main: '#2f6b52', mate: '#e6f2c9', mainName: '森绿', mateName: '嫩芽绿' },
  { key: 'neon', name: '墨黑 · 荧光绿', main: '#0e1513', mate: '#4cd01e', mainName: '墨黑', mateName: '荧光绿' },
  { key: 'sakura', name: '藏青 · 樱粉', main: '#2b3674', mate: '#f6c7d3', mainName: '藏青', mateName: '樱粉' },
  { key: 'royal', name: '牛仔蓝 · 浅灰蓝', main: '#3a5a98', mate: '#d3deef', mainName: '牛仔蓝', mateName: '浅灰蓝' },
  { key: 'coffee', name: '咖啡 · 驼金', main: '#4a321d', mate: '#d9b27c', mainName: '咖啡', mateName: '驼金' },
  { key: 'lavender', name: '薰衣草紫 · 雾蓝', main: '#6f56b8', mate: '#dce7f8', mainName: '薰衣草紫', mateName: '雾蓝' },
  { key: 'space', name: '深空黑 · 海蓝', main: '#05070d', mate: '#2f8cf9', mainName: '深空黑', mateName: '海蓝' },
  { key: 'mono', name: '纯黑 · 纯白', main: '#0d0c0c', mate: '#ffffff', mainName: '纯黑', mateName: '纯白' },
  { key: 'coral', name: '炭褐 · 珊瑚橙', main: '#201714', mate: '#f75943', mainName: '炭褐', mateName: '珊瑚橙' },
]
export const CUSTOM = 'custom'
export const DEFAULT_SCHEME = 'space'
export const DEFAULT_NAV_STYLE: NavStyle = 'fill'

// ---------------------------------------------------------------- 外观（明暗）
const mq = typeof window !== 'undefined' && window.matchMedia ? window.matchMedia('(prefers-color-scheme: dark)') : null
function readMode(): ThemeMode {
  const v = localStorage.getItem(KEY)
  return v === 'dark' || v === 'system' ? v : 'light'
}
function resolve(mode: ThemeMode): 'light' | 'dark' {
  return mode === 'system' ? (mq?.matches ? 'dark' : 'light') : mode
}

/** 用户选择的外观 */
export const themeMode = ref<ThemeMode>(readMode())
/** 实际生效的明暗（跟随系统时随系统变化） */
export const theme = ref<'light' | 'dark'>(resolve(themeMode.value))
export const sidebarCollapsed = ref(localStorage.getItem('cloudai.sidebar') === '1')

function applyTheme() {
  document.documentElement.setAttribute('data-theme', theme.value)
}
applyTheme()
watch(themeMode, (v) => {
  localStorage.setItem(KEY, v)
  theme.value = resolve(v)
})
watch(theme, applyTheme)
mq?.addEventListener?.('change', () => {
  if (themeMode.value === 'system') theme.value = resolve('system')
})
watch(sidebarCollapsed, (v) => localStorage.setItem('cloudai.sidebar', v ? '1' : '0'))

// ---------------------------------------------------------------- 配色
interface StoredScheme { key: string; main: string; mate: string }
function readScheme(): StoredScheme {
  let custom = { main: '#2b4bff', mate: '#ffffff' }
  try {
    const v = JSON.parse(localStorage.getItem(SCHEME_KEY) || 'null')
    if (v && typeof v === 'object') {
      custom = { main: normalizeHex(v.main) || custom.main, mate: normalizeHex(v.mate) || custom.mate }
      if (v.key === CUSTOM || SCHEMES.some((s) => s.key === v.key)) return { key: v.key, ...custom }
    }
  } catch { /* 存储内容损坏时回到默认 */ }
  // 旧版本只存了一个主题色：当作自定义主色保留下来
  const legacy = normalizeHex(localStorage.getItem(LEGACY_ACCENT_KEY))
  if (legacy) {
    localStorage.removeItem(LEGACY_ACCENT_KEY)
    return { key: CUSTOM, main: legacy, mate: '#ffffff' }
  }
  // 没存过，或存的是已经下线的旧配色：用默认配色
  return { key: DEFAULT_SCHEME, ...custom }
}
const stored = readScheme()
/** 当前配色：内置配色的 key，或 custom */
export const schemeKey = ref<string>(stored.key)
/** 「自己选」的两个颜色（切到内置配色时也保留着） */
export const customMain = ref<string>(stored.main)
export const customMate = ref<string>(stored.mate)
export const scheme = computed<Scheme>(() =>
  SCHEMES.find((s) => s.key === schemeKey.value)
  || { key: CUSTOM, name: '自己选', main: customMain.value, mate: customMate.value, mainName: '自定义', mateName: '自定义' })

export function setScheme(key: string) {
  if (key === CUSTOM || SCHEMES.some((s) => s.key === key)) schemeKey.value = key
}
/** 自己选颜色；不是合法色值时忽略并返回 false */
export function setCustomColor(which: 'main' | 'mate', value: string): boolean {
  const hex = normalizeHex(value)
  if (!hex) return false
  // 从内置配色出发改其中一个颜色时，另一个颜色沿用当前配色
  if (schemeKey.value !== CUSTOM) {
    customMain.value = scheme.value.main
    customMate.value = scheme.value.mate
  }
  if (which === 'main') customMain.value = hex
  else customMate.value = hex
  schemeKey.value = CUSTOM
  return true
}

// ---------------------------------------------------------------- 导航栏
export const navStyle = ref<NavStyle>(localStorage.getItem(NAV_STYLE_KEY) === 'light' ? 'light' : localStorage.getItem(NAV_STYLE_KEY) === 'fill' ? 'fill' : DEFAULT_NAV_STYLE)
export const navPosition = ref<NavPosition>(localStorage.getItem(NAV_KEY) === 'top' ? 'top' : 'side')

// ---------------------------------------------------------------- 字号 / 字体 / 圆角
/** 正文字号（base.css 里 body 的 13px 是「标准」）；其余文字按同一比例缩放 */
const BASE_FONT_PX = 13
export const FONT_SIZES: FontSizeOption[] = [
  { key: 'sm', label: '小', px: 12 },
  { key: 'md', label: '标准', px: 13 },
  { key: 'lg', label: '大', px: 14 },
  { key: 'xl', label: '特大', px: 15 },
]
/**
 * 字体只用设备上已安装的，不联网下载；families 为空表示系统默认字体。
 * 同一种字体在不同系统上名字不同（如宋体：macOS 是 Songti SC，Windows 是 SimSun），所以各列几个候选。
 */
export const FONTS: FontOption[] = [
  { key: 'system', label: '系统默认', families: [] },
  { key: 'serif', label: '宋体', families: ['Songti SC', 'STSong', 'SimSun', 'Source Han Serif SC', 'Noto Serif CJK SC', 'Noto Serif SC'] },
  { key: 'kai', label: '楷体', families: ['Kaiti SC', 'STKaiti', 'KaiTi', 'AR PL UKai CN'] },
  { key: 'round', label: '圆体', families: ['Yuanti SC', 'YouYuan'] },
  { key: 'mono', label: '等宽', families: ['SF Mono', 'JetBrains Mono', 'Menlo', 'Consolas', 'Liberation Mono', 'DejaVu Sans Mono'] },
]
export const RADII: RadiusOption[] = [
  { key: 'none', label: '直角', scale: 0 },
  { key: 'sm', label: '小', scale: 0.5 },
  { key: 'md', label: '标准', scale: 1 },
  { key: 'lg', label: '大', scale: 1.5 },
]
export const DEFAULT_FONT_SIZE = 'md'
export const DEFAULT_FONT = 'system'
export const DEFAULT_RADIUS = 'md'

function pick<T extends { key: string }>(list: T[], key: string | null | undefined, fallback: string): string {
  return key && list.some((o) => o.key === key) ? key : fallback
}
export const fontSizeKey = ref<string>(pick(FONT_SIZES, localStorage.getItem(FONT_SIZE_KEY), DEFAULT_FONT_SIZE))
export const fontKey = ref<string>(pick(FONTS, localStorage.getItem(FONT_KEY), DEFAULT_FONT))
export const radiusKey = ref<string>(pick(RADII, localStorage.getItem(RADIUS_KEY), DEFAULT_RADIUS))

/** 某个字体选项对应的 font-family（始终用系统默认字体兜底，设备上没装时等同于系统默认） */
export function fontStack(o: FontOption): string {
  return o.families.length ? `${o.families.map((f) => `"${f}"`).join(', ')}, var(--font-base)` : 'var(--font-base)'
}

const probeCache = new Map<string, boolean>()
/**
 * 设备上有没有这款字体：有的话，用它排出来的文字宽度会和通用字体不一样。
 * 用页面里真实排版来量，不用 canvas —— macOS 自带的楷体、圆体等字体在 canvas 里量不出来，但页面上其实能用。
 */
function hasFamily(family: string): boolean {
  const hit = probeCache.get(family)
  if (hit !== undefined) return hit
  if (typeof document === 'undefined' || !document.body) return true // 还量不了时当作有，至少不会把选项藏掉
  const el = document.createElement('span')
  el.textContent = 'mmmmmmmmmmlliI10Oo@#永字'
  el.setAttribute('aria-hidden', 'true')
  el.style.cssText = 'position:absolute;left:-9999px;top:0;font-size:72px;white-space:nowrap;visibility:hidden;pointer-events:none'
  document.body.appendChild(el)
  const width = (font: string) => { el.style.fontFamily = font; return el.getBoundingClientRect().width }
  const ok = ['monospace', 'sans-serif', 'serif'].some((g) => width(`"${family}", ${g}`) !== width(g))
  el.remove()
  probeCache.set(family, ok)
  return ok
}
/** 这个字体选项在当前设备上能不能用 */
export function fontAvailable(o: FontOption): boolean {
  return !o.families.length || o.families.some(hasFamily)
}

function applyTypography() {
  const st = document.documentElement.style
  const set = (name: string, value: string | null) => (value === null ? st.removeProperty(name) : st.setProperty(name, value))
  const size = FONT_SIZES.find((o) => o.key === fontSizeKey.value)
  set('--font-scale', size && size.px !== BASE_FONT_PX ? String(size.px / BASE_FONT_PX) : null)
  const font = FONTS.find((o) => o.key === fontKey.value)
  set('--font', font && font.families.length ? fontStack(font) : null)
  const radius = RADII.find((o) => o.key === radiusKey.value)
  set('--radius-scale', radius && radius.scale !== 1 ? String(radius.scale) : null)
}
applyTypography()
watch(fontSizeKey, (v) => { localStorage.setItem(FONT_SIZE_KEY, v); applyTypography() })
watch(fontKey, (v) => { localStorage.setItem(FONT_KEY, v); applyTypography() })
watch(radiusKey, (v) => { localStorage.setItem(RADIUS_KEY, v); applyTypography() })

// ---------------------------------------------------------------- 变量派生
const DARK_BG: RGB = [15, 17, 21]
const DARK_ELEV: RGB = [23, 26, 32]
const LIGHT_NEUTRAL: RGB = [243, 244, 246]
const INK: RGB = [11, 18, 32]

/** 有明确色相、可以当「动作色」用的颜色（排除黑白灰和过深过浅的颜色） */
function isChromatic(c: RGB): boolean {
  const [, s, l] = rgbToHsl(c)
  return s >= 0.25 && l >= 0.12 && l <= 0.9
}
/** 保持色相，逐步提亮到对比度达标（深色模式用，比掺白更不容易发灰） */
function lift(c: RGB, against: RGB, min: number): RGB {
  let [h, s, l] = rgbToHsl(c)
  let out = c
  for (let i = 0; i < 45 && contrast(out, against) < min; i++) {
    l = Math.min(0.94, l + 0.02)
    out = hslToRgb(h, s, l)
  }
  return out
}
function lighten(c: RGB, d: number): RGB {
  const [h, s, l] = rgbToHsl(c)
  return hslToRgb(h, s, Math.min(0.94, l + d))
}
/** 主色上能不能用白字（白字不够清晰时换成深色字，例如荧光绿上用深色字） */
function whiteOn(bg: RGB): boolean {
  return contrast(bg, WHITE) >= 3
}
function onColor(bg: RGB): string {
  return whiteOn(bg) ? '#ffffff' : rgbToHex(INK)
}

export interface SchemeVars {
  /** 内容区用的 --primary-* 一套 */
  light: Record<string, string>
  dark: Record<string, string>
  /** 导航栏「主色铺底」时的 --nav-* 一套 */
  lightNav: Record<string, string>
  darkNav: Record<string, string>
  /** 主色太浅，浅色模式下被自动加深 */
  adjusted: boolean
}

function navFill(main: RGB, mate: RGB, dark: boolean): Record<string, string> {
  // 深色模式下把主色压暗一些，避免大面积亮色刺眼
  const bg = dark ? mix(main, DARK_BG, 0.4) : main
  const on: RGB = contrast(bg, WHITE) >= 2.2 ? WHITE : INK
  const a = (o: number) => `rgba(${rgbList(on)}, ${o})`
  // 选中项用搭配色；搭配色和底色太接近时退回半透明
  const mateOk = contrast(mate, bg) >= 1.7
  const activeBg = mateOk ? rgbToHex(mate) : a(0.2)
  const activeText = mateOk ? rgbToHex(ensureContrast(bg, mate, 4.5, luminance(mate) > 0.4 ? BLACK : WHITE)) : rgbToHex(on)
  return {
    '--nav-bg': rgbToHex(bg),
    '--nav-text': a(0.82),
    '--nav-text-strong': rgbToHex(on),
    '--nav-text-dim': a(0.58),
    '--nav-hover': a(0.1),
    '--nav-active-bg': activeBg,
    '--nav-active-text': activeText,
    '--nav-border': a(0.08),
    '--nav-divider': a(0.14),
    '--nav-elev': a(0.1),
    '--nav-elev-border': a(0.18),
    '--nav-brand-bg': a(0.08),
    '--nav-brand-border': a(0.14),
    '--nav-accent': mateOk ? rgbToHex(mate) : rgbToHex(on),
    '--nav-top-active': rgbToHex(on),
    '--nav-badge-bg': activeBg,
    '--nav-badge-text': activeText,
    '--nav-avatar-bg': activeBg,
    '--nav-avatar-text': activeText,
    '--nav-scroll': a(0.28),
  }
}

/** 由「主色 + 搭配色」派生出浅色、深色两套变量 */
export function schemeVars(mainHex: string, mateHex: string): SchemeVars {
  const main = hexToRgb(mainHex), mate = hexToRgb(mateHex)
  // 动作色（按钮、链接、选中态）：主色有明确色相就用主色；主色是黑白灰（如午夜黑）而搭配色有色相时用搭配色
  const action = isChromatic(main) ? main : isChromatic(mate) ? mate : main
  const chroma = isChromatic(action)
  const second = isChromatic(mate) && rgbToHex(mate) !== rgbToHex(action) ? mate : null

  // 浅色：太浅的颜色在白底上看不清，自动加深到可读
  const p = ensureContrast(action, WHITE, 2.6, BLACK)
  const light: Record<string, string> = {
    '--primary': rgbToHex(p),
    '--primary-hover': rgbToHex(mix(p, BLACK, 0.12)),
    '--primary-soft': rgbToHex(mix(p, WHITE, 0.91)),
    '--primary-soft-2': rgbToHex(mix(p, WHITE, 0.82)),
    '--primary-text': rgbToHex(ensureContrast(mix(p, BLACK, 0.18), WHITE, 4.6, BLACK)),
    // 渐变的另一端：搭配色在白底上够清楚时用搭配色，否则用主色自己的深浅 —— 不引入第三种颜色
    '--primary-2': rgbToHex(second && contrast(second, WHITE) >= 2.2 ? second : whiteOn(p) ? mix(p, BLACK, 0.16) : mix(p, WHITE, 0.25)),
    '--primary-rgb': rgbList(p),
    '--on-primary': onColor(p),
    '--bg-active': rgbToHex(mix(p, LIGHT_NEUTRAL, 0.945)),
  }
  // 深色：保持色相提亮，保证在深色底上清晰
  // 黑白灰配色（如纯黑 · 纯白）在深色模式下直接提到接近白色，按钮是白底深字
  const d = lift(action, DARK_ELEV, chroma ? 4.2 : 11)
  const dark: Record<string, string> = {
    '--primary': rgbToHex(d),
    '--primary-hover': rgbToHex(lighten(d, 0.07)),
    '--primary-soft': rgbToHex(mix(DARK_BG, d, 0.17)),
    '--primary-soft-2': rgbToHex(mix(DARK_BG, d, 0.29)),
    '--primary-text': rgbToHex(lift(lighten(d, 0.08), DARK_ELEV, 6.5)),
    '--primary-2': rgbToHex(second ? lift(second, DARK_ELEV, 4.2) : lighten(d, 0.07)),
    '--primary-rgb': rgbList(d),
    '--on-primary': onColor(d),
    '--bg-active': rgbToHex(mix(DARK_ELEV, d, 0.15)),
  }
  return {
    light, dark,
    lightNav: navFill(main, mate, false),
    darkNav: navFill(main, mate, true),
    adjusted: rgbToHex(p) !== rgbToHex(action),
  }
}

function block(selector: string, vars: Record<string, string>) {
  return `${selector}{${Object.entries(vars).map(([k, v]) => `${k}:${v}`).join(';')}}`
}
function applyScheme() {
  const id = 'cloudai-scheme'
  let el = document.getElementById(id) as HTMLStyleElement | null
  if (!el) {
    el = document.createElement('style')
    el.id = id
    document.head.appendChild(el)
  }
  const { main, mate } = scheme.value
  const v = schemeVars(main, mate)
  el.textContent = block('html:root', v.light) + block('html[data-theme="dark"]', v.dark)
    + block('html[data-nav="fill"]', v.lightNav) + block('html[data-nav="fill"][data-theme="dark"]', v.darkNav)
  document.documentElement.setAttribute('data-nav', navStyle.value)
}
applyScheme()
watch([schemeKey, customMain, customMate], () => {
  localStorage.setItem(SCHEME_KEY, JSON.stringify({ key: schemeKey.value, main: customMain.value, mate: customMate.value }))
  applyScheme()
})
watch(navStyle, (v) => {
  localStorage.setItem(NAV_STYLE_KEY, v)
  document.documentElement.setAttribute('data-nav', v)
})
watch(navPosition, (v) => localStorage.setItem(NAV_KEY, v))

// ---------------------------------------------------------------- 整体读写（恢复默认 / 跟着账号走）
export interface UiPrefs {
  v: 1; mode: ThemeMode; scheme: string; main: string; mate: string; navStyle: NavStyle; navPos: NavPosition
  fontSize: string; font: string; radius: string
}

export function snapshotPrefs(): UiPrefs {
  return {
    v: 1, mode: themeMode.value, scheme: schemeKey.value, main: customMain.value, mate: customMate.value, navStyle: navStyle.value, navPos: navPosition.value,
    fontSize: fontSizeKey.value, font: fontKey.value, radius: radiusKey.value,
  }
}
/** 套用一份设置（来自账号）；字段不合法的部分保持现状 */
export function applyPrefs(p: Partial<UiPrefs> | null | undefined) {
  if (!p || typeof p !== 'object') return
  if (p.mode === 'light' || p.mode === 'dark' || p.mode === 'system') themeMode.value = p.mode
  const main = normalizeHex(p.main as string), mate = normalizeHex(p.mate as string)
  if (main) customMain.value = main
  if (mate) customMate.value = mate
  if (typeof p.scheme === 'string') setScheme(p.scheme)
  if (p.navStyle === 'fill' || p.navStyle === 'light') navStyle.value = p.navStyle
  if (p.navPos === 'side' || p.navPos === 'top') navPosition.value = p.navPos
  // 账号里的设置是加这三项之前保存的话就没有这几个字段，保持现状
  fontSizeKey.value = pick(FONT_SIZES, p.fontSize, fontSizeKey.value)
  fontKey.value = pick(FONTS, p.font, fontKey.value)
  radiusKey.value = pick(RADII, p.radius, radiusKey.value)
}
export const isDefaultAppearance = computed(() =>
  themeMode.value === 'light' && schemeKey.value === DEFAULT_SCHEME && navStyle.value === DEFAULT_NAV_STYLE && navPosition.value === 'side'
  && fontSizeKey.value === DEFAULT_FONT_SIZE && fontKey.value === DEFAULT_FONT && radiusKey.value === DEFAULT_RADIUS)
/** 恢复默认外观 */
export function resetAppearance() {
  themeMode.value = 'light'
  schemeKey.value = DEFAULT_SCHEME
  navStyle.value = DEFAULT_NAV_STYLE
  navPosition.value = 'side'
  fontSizeKey.value = DEFAULT_FONT_SIZE
  fontKey.value = DEFAULT_FONT
  radiusKey.value = DEFAULT_RADIUS
}
