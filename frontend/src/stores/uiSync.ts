import { ref, watch } from 'vue'
import { http, session } from '@/api/http'
import {
  applyPrefs, customMain, customMate, fontKey, fontSizeKey, navPosition, navStyle, radiusKey, schemeKey, snapshotPrefs, themeMode, type UiPrefs,
} from './ui'

/**
 * 主题设置跟着账号走：
 *   - 登录后（bootstrap）读一次账号里保存的设置并套用；账号里还没有时沿用当前浏览器的设置
 *   - 之后每次改动都防抖保存到账号；未登录（登录页）时只保存在当前浏览器
 */
/** 最近一次保存是否成功（给设置面板显示状态用） */
export const prefsSync = ref<'idle' | 'saving' | 'saved' | 'error'>('idle')

let timer: ReturnType<typeof setTimeout> | undefined
let lastSaved = ''

async function save() {
  if (!session.token) return
  const body = snapshotPrefs()
  const raw = JSON.stringify(body)
  if (raw === lastSaved) return
  prefsSync.value = 'saving'
  try {
    await http.put('/auth/prefs', body, { silent: true })
    lastSaved = raw
    prefsSync.value = 'saved'
  } catch {
    // 保存失败不打断操作：设置仍保留在当前浏览器，下次改动时再试
    prefsSync.value = 'error'
  }
}

watch([themeMode, schemeKey, customMain, customMate, navStyle, navPosition, fontSizeKey, fontKey, radiusKey], () => {
  if (!session.token) return
  clearTimeout(timer)
  timer = setTimeout(save, 500)
})

/** 登录后调用：把账号里的设置套用到当前浏览器 */
export async function loadRemotePrefs() {
  if (!session.token) return
  try {
    const p = await http.get<Partial<UiPrefs>>('/auth/prefs', undefined, { silent: true })
    if (p && p.v) {
      applyPrefs(p)
      // 套用后与账号里的一致，随后触发的 watch 不需要再保存一次
      lastSaved = JSON.stringify(snapshotPrefs())
      prefsSync.value = 'saved'
    }
  } catch { /* 读不到就用当前浏览器里的设置 */ }
}
