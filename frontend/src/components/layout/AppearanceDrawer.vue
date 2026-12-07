<script setup lang="ts">
import { computed, reactive, watch } from 'vue'
import { Check, Pipette, RotateCcw } from 'lucide-vue-next'
import Drawer from '@/components/ui/Drawer.vue'
import ThemeMini from '@/components/layout/ThemeMini.vue'
import {
  CUSTOM, FONTS, FONT_SIZES, RADII, SCHEMES, customMain, customMate, fontAvailable, fontKey, fontSizeKey, fontStack, isDefaultAppearance,
  navPosition, navStyle, radiusKey, resetAppearance, scheme, schemeKey, schemeVars,
  setCustomColor, setScheme, theme, themeMode, type NavPosition, type NavStyle, type ThemeMode,
} from '@/stores/ui'
import { prefsSync } from '@/stores/uiSync'
import { normalizeHex } from '@/utils/color'

/** 主题设置：外观、配色（主色 + 搭配色）、导航栏、导航位置、字号、字体、圆角。改动即时生效，并跟着账号走 */
defineProps<{ open: boolean }>()
const emit = defineEmits<{ (e: 'close'): void }>()

const sv = computed(() => schemeVars(scheme.value.main, scheme.value.mate))

/** 缩略预览用的颜色：某个明暗 + 某种导航栏样式下的样子 */
function look(mode: 'light' | 'dark', nav: NavStyle): Record<string, string> {
  const v = sv.value
  const dark = mode === 'dark'
  const p = dark ? v.dark : v.light
  const n = dark ? v.darkNav : v.lightNav
  const fill = nav === 'fill'
  return {
    '--m-bg': dark ? '#0f1218' : '#f3f5f9',
    '--m-card': dark ? '#1c212b' : '#ffffff',
    '--m-nav': fill ? n['--nav-bg'] : dark ? '#171b22' : '#e7eaf0',
    '--m-line': fill ? n['--nav-text-strong'] : dark ? '#3a414e' : '#bcc3cf',
    '--m-bar': p['--primary'],
  }
}

const modes: { key: ThemeMode; label: string }[] = [
  { key: 'system', label: '系统' },
  { key: 'light', label: '浅色' },
  { key: 'dark', label: '深色' },
]
const navStyles: { key: NavStyle; label: string }[] = [
  { key: 'fill', label: '主色铺底' },
  { key: 'light', label: '浅色' },
]
const navPositions: { key: NavPosition; label: string }[] = [
  { key: 'side', label: '侧边' },
  { key: 'top', label: '顶部' },
]

// ---------------- 自己选：主色 / 搭配色
const tiles = computed(() => [
  { key: 'main' as const, label: '主色', name: scheme.value.mainName, value: scheme.value.main },
  { key: 'mate' as const, label: '搭配色', name: scheme.value.mateName, value: scheme.value.mate },
])
const hex = reactive({ main: scheme.value.main.toUpperCase(), mate: scheme.value.mate.toUpperCase() })
const invalid = reactive({ main: false, mate: false })
watch(() => [scheme.value.main, scheme.value.mate], ([m, t]) => {
  if (normalizeHex(hex.main) !== m) hex.main = m.toUpperCase()
  if (normalizeHex(hex.mate) !== t) hex.mate = t.toUpperCase()
  invalid.main = invalid.mate = false
})
function onHex(which: 'main' | 'mate') {
  const v = normalizeHex(hex[which])
  invalid[which] = !v && hex[which].trim().length > 0
  if (v && v !== scheme.value[which]) setCustomColor(which, v)
}
function onHexBlur(which: 'main' | 'mate') {
  hex[which] = scheme.value[which].toUpperCase()
  invalid[which] = false
}
/** 主色太浅时按钮上的字会看不清，浅色模式下会自动加深，提示一下实际生效的颜色 */
const adjusted = computed(() => (sv.value.adjusted && theme.value === 'light' ? sv.value.light['--primary'].toUpperCase() : ''))

// ---------------- 字号 / 字体 / 圆角
// 示意图里的大小都用内联样式写死，不跟着当前设置变，这样几个选项之间才好比较
/** 字号示意：把相邻两档 1px 的差别放大到看得出来 */
const sizeDemo = (px: number) => `${16 + (px - 13) * 3}px`
const radiusDemo = (scale: number) => `${Math.round(8 * scale)}px`
/**
 * 只列出这台设备上装了的字体。当前选中的那款即使没装也列出来：
 * 设置跟着账号走，可能是在别的设备上选的，这时提示一下现在显示的是系统默认字体
 */
const fonts = computed(() => FONTS.map((f) => ({ ...f, ok: fontAvailable(f) })).filter((f) => f.ok || f.key === fontKey.value))
const fontMissing = computed(() => fonts.value.find((f) => f.key === fontKey.value && !f.ok)?.label || '')
</script>

<template>
  <Drawer :open="open" title="主题设置" subtitle="外观、配色、导航栏、字号、字体和圆角。改动即时生效，并跟着账号走。" width="384px" @close="emit('close')">
    <section class="sec">
      <div class="sec-title">外观</div>
      <div class="grid">
        <button v-for="m in modes" :key="m.key" type="button" class="pick" :class="{ on: themeMode === m.key }" :aria-pressed="themeMode === m.key" @click="themeMode = m.key">
          <span class="art">
            <span class="clip">
              <ThemeMini :vars="look(m.key === 'dark' ? 'dark' : 'light', navStyle)" />
              <ThemeMini v-if="m.key === 'system'" class="half" :vars="look('dark', navStyle)" />
            </span>
            <Check v-if="themeMode === m.key" class="badge" />
          </span>
          <span class="pick-label">{{ m.label }}</span>
        </button>
      </div>
      <div v-if="themeMode === 'system'" class="hint">当前系统是{{ theme === 'dark' ? '深色' : '浅色' }}，系统切换时自动跟随</div>
    </section>

    <section class="sec">
      <div class="sec-title">配色 <span class="sec-tip">每组两个颜色：主色和搭配色</span></div>
      <div class="grid">
        <button
          v-for="s in SCHEMES" :key="s.key" type="button" class="pick" :class="{ on: schemeKey === s.key }" :aria-pressed="schemeKey === s.key"
          :title="s.name" @click="setScheme(s.key)"
        >
          <span class="art">
            <span class="clip duo"><i :style="{ background: s.main }" /><i :style="{ background: s.mate }" /></span>
            <Check v-if="schemeKey === s.key" class="badge" />
          </span>
          <span class="pick-label">{{ s.name }}</span>
        </button>
        <button type="button" class="pick" :class="{ on: schemeKey === CUSTOM }" :aria-pressed="schemeKey === CUSTOM" title="自己选两个颜色" @click="setScheme(CUSTOM)">
          <span class="art">
            <span class="clip duo"><i :style="{ background: customMain }" /><i :style="{ background: customMate }" /></span>
            <span class="pip"><Pipette /></span>
            <Check v-if="schemeKey === CUSTOM" class="badge" />
          </span>
          <span class="pick-label">自己选</span>
        </button>
      </div>

      <div class="tiles">
        <div v-for="t in tiles" :key="t.key" class="tile" :class="{ invalid: invalid[t.key] }">
          <label class="tile-color" :style="{ background: t.value }" :title="`点击选择${t.label}`">
            <input type="color" :value="t.value" :aria-label="`选择${t.label}`" @input="setCustomColor(t.key, ($event.target as HTMLInputElement).value)" />
          </label>
          <div class="tile-meta">
            <span class="tile-label">{{ t.label }}</span>
            <span class="tile-name">{{ t.name }}</span>
            <input
              v-model="hex[t.key]" class="tile-hex" maxlength="7" spellcheck="false" :aria-label="`${t.label}色值`"
              @input="onHex(t.key)" @blur="onHexBlur(t.key)" @keydown.enter="($event.target as HTMLInputElement).blur()"
            />
          </div>
        </div>
      </div>
      <div v-if="invalid.main || invalid.mate" class="hint warn">请输入 6 位十六进制色值，例如 #09318D</div>
      <div v-else-if="adjusted" class="hint">主色偏浅，为保证按钮文字可读，按钮和链接自动加深为 <i class="chip" :style="{ background: adjusted }" /><span class="mono">{{ adjusted }}</span></div>
      <div v-else class="hint">点色块取色，或直接改色值；改动后自动切到「自己选」</div>
    </section>

    <section class="sec">
      <div class="sec-title">导航栏</div>
      <div class="grid">
        <button v-for="n in navStyles" :key="n.key" type="button" class="pick" :class="{ on: navStyle === n.key }" :aria-pressed="navStyle === n.key" @click="navStyle = n.key">
          <span class="art">
            <span class="clip"><ThemeMini :vars="look(theme, n.key)" :top="navPosition === 'top'" /></span>
            <Check v-if="navStyle === n.key" class="badge" />
          </span>
          <span class="pick-label">{{ n.label }}</span>
        </button>
      </div>
    </section>

    <section class="sec">
      <div class="sec-title">导航位置</div>
      <div class="grid">
        <button v-for="n in navPositions" :key="n.key" type="button" class="pick" :class="{ on: navPosition === n.key }" :aria-pressed="navPosition === n.key" @click="navPosition = n.key">
          <span class="art">
            <span class="clip"><ThemeMini :vars="look(theme, navStyle)" :top="n.key === 'top'" /></span>
            <Check v-if="navPosition === n.key" class="badge" />
          </span>
          <span class="pick-label">{{ n.label }}</span>
        </button>
      </div>
    </section>

    <section class="sec">
      <div class="sec-title">字号</div>
      <div class="grid g4">
        <button
          v-for="o in FONT_SIZES" :key="o.key" type="button" class="pick" :class="{ on: fontSizeKey === o.key }" :aria-pressed="fontSizeKey === o.key"
          :title="`正文 ${o.px}px`" @click="fontSizeKey = o.key"
        >
          <span class="art low">
            <span class="clip demo"><b :style="{ fontSize: sizeDemo(o.px) }">Aa</b></span>
            <Check v-if="fontSizeKey === o.key" class="badge" />
          </span>
          <span class="pick-label">{{ o.label }}</span>
        </button>
      </div>
    </section>

    <section class="sec">
      <div class="sec-title">字体 <span class="sec-tip">只列出这台设备上已安装的字体</span></div>
      <div class="grid">
        <button v-for="f in fonts" :key="f.key" type="button" class="pick" :class="{ on: fontKey === f.key }" :aria-pressed="fontKey === f.key" @click="fontKey = f.key">
          <span class="art low">
            <span class="clip demo"><b :style="{ fontFamily: fontStack(f), fontSize: '17px' }">永 Ag</b></span>
            <Check v-if="fontKey === f.key" class="badge" />
          </span>
          <span class="pick-label">{{ f.label }}</span>
        </button>
      </div>
      <div v-if="fontMissing" class="hint">这台设备没有安装「{{ fontMissing }}」，现在显示的是系统默认字体</div>
    </section>

    <section class="sec">
      <div class="sec-title">圆角</div>
      <div class="grid g4">
        <button v-for="o in RADII" :key="o.key" type="button" class="pick" :class="{ on: radiusKey === o.key }" :aria-pressed="radiusKey === o.key" @click="radiusKey = o.key">
          <span class="art low">
            <span class="clip demo"><i class="corner" :style="{ borderRadius: radiusDemo(o.scale) }" /></span>
            <Check v-if="radiusKey === o.key" class="badge" />
          </span>
          <span class="pick-label">{{ o.label }}</span>
        </button>
      </div>
    </section>

    <template #footer>
      <span v-if="prefsSync === 'error'" class="sync warn">未能保存到账号，已保存在当前浏览器</span>
      <span v-else-if="prefsSync === 'saving'" class="sync">保存中…</span>
      <span v-else-if="prefsSync === 'saved'" class="sync">已保存到账号</span>
      <div class="spacer" />
      <button class="btn" :disabled="isDefaultAppearance" @click="resetAppearance"><RotateCcw /> 恢复默认</button>
      <button class="btn btn-primary" @click="emit('close')">完成</button>
    </template>
  </Drawer>
</template>

<style scoped>
.sec { margin-bottom: 22px; }
.sec-title { font-size: 13px; font-weight: 650; margin-bottom: 12px; display: flex; align-items: baseline; gap: 8px; }
.sec-tip { font-size: 12px; font-weight: 400; color: var(--text-3); }
.hint { font-size: 12px; color: var(--text-3); margin-top: 10px; display: flex; align-items: center; gap: 5px; flex-wrap: wrap; line-height: 1.5; }
.hint.warn { color: var(--red-text); }
.chip { width: 11px; height: 11px; border-radius: 3px; display: inline-block; box-shadow: inset 0 0 0 1px rgba(0, 0, 0, .12); }

/* 三列卡片：上面是示意图，下面是名称，选中时描边 + 右上角对勾 */
.grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 14px 10px; }
.pick { display: flex; flex-direction: column; align-items: stretch; gap: 7px; padding: 0; border: none; background: transparent; cursor: pointer; min-width: 0; }
.art { position: relative; display: block; height: 58px; border-radius: 9px; border: 1.5px solid var(--border); transition: border-color .15s, box-shadow .15s; }
.pick:hover .art { border-color: var(--border-strong); }
.pick.on .art { border-color: var(--primary); box-shadow: 0 0 0 1.5px var(--primary); }
.pick:focus-visible { outline: none; }
.pick:focus-visible .art { box-shadow: var(--ring); }
.clip { position: absolute; inset: 0; border-radius: 7px; overflow: hidden; display: block; }
.half { position: absolute; inset: 0; clip-path: polygon(100% 0, 100% 100%, 0 100%); }
.badge { position: absolute; top: -8px; right: -8px; width: 19px; height: 19px; padding: 3px; border-radius: 50%; background: var(--primary); color: var(--on-primary); border: 2px solid var(--bg-elev); box-sizing: border-box; }
.pick-label { font-size: 12px; color: var(--text-2); text-align: center; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.pick.on .pick-label { color: var(--text); font-weight: 600; }

/* 配色：左主色、右搭配色 */
.duo { display: flex; }
.duo i { display: block; }
.duo i:first-child { flex: 0 0 62%; }
.duo i:last-child { flex: 1; }
.pip { position: absolute; left: 7px; bottom: 7px; width: 19px; height: 19px; border-radius: 50%; background: #fff; color: #1f2937; display: flex; align-items: center; justify-content: center; box-shadow: 0 1px 3px rgba(0, 0, 0, .25); }
.pip svg { width: 11px; height: 11px; }

/* 主色 / 搭配色 两块色卡：点色块取色，色值可直接改 */
.tiles { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; margin-top: 14px; }
.tile { border: 1.5px solid var(--border); border-radius: 10px; overflow: hidden; background: var(--bg-elev); transition: border-color .15s; }
.tile:focus-within { border-color: var(--primary); }
.tile.invalid { border-color: var(--red); }
.tile-color { display: block; position: relative; height: 34px; cursor: pointer; border-bottom: 1px solid var(--border); }
.tile-color input { position: absolute; inset: 0; width: 100%; height: 100%; opacity: 0; cursor: pointer; padding: 0; border: none; }
.tile-meta { display: flex; flex-direction: column; padding: 7px 10px 8px; min-width: 0; }
.tile-label { font-size: 11px; color: var(--text-3); }
.tile-name { font-size: 13px; font-weight: 650; margin-top: 1px; }
.tile-hex { margin-top: 1px; width: 100%; padding: 0; border: none; outline: none; background: transparent; font-family: var(--mono); font-size: 11.5px; color: var(--text-3); }
.tile-hex:focus { color: var(--text); }

/* 字号 / 字体 / 圆角：矮一点的卡片，中间放文字或形状示意 */
.grid.g4 { grid-template-columns: repeat(4, minmax(0, 1fr)); }
.art.low { height: 46px; }
.demo { display: flex; align-items: center; justify-content: center; background: var(--bg-muted); color: var(--text); }
.demo b { font-weight: 600; line-height: 1; white-space: nowrap; }
.corner { display: block; width: 34px; height: 22px; border: 1.5px solid var(--primary); background: var(--primary-soft); }

.sync { font-size: 12px; color: var(--text-3); align-self: center; }
.sync.warn { color: var(--orange-text); }
</style>
