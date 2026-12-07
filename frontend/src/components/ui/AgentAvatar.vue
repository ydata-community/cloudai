<script setup lang="ts">
import { computed } from 'vue'
import { AVATAR_SHADES, colorOf, initials } from '@/utils/format'
import { PRESET_AVATARS } from './avatars'

/** Agent 头像：avatar 为 preset:<n>、color:#hex、图片 URL，或为空时按名称取首字 + 稳定底色 */
const props = withDefaults(defineProps<{ name: string; avatar?: string | null; size?: number; radius?: number; letters?: number }>(), {
  size: 24, radius: 7, letters: 1,
})

const isImg = computed(() => !!props.avatar && /^(https?:|data:|\/)/.test(props.avatar))
const presetIndex = computed(() => {
  const m = /^preset:(\d+)$/.exec(props.avatar || '')
  return m ? Number(m[1]) % PRESET_AVATARS.length : -1
})
const preset = computed(() => (presetIndex.value < 0 ? null : PRESET_AVATARS[presetIndex.value]))
/** 预设头像的底色：主色的四档深浅轮着用，相邻的头像能分得开 */
const presetBg = computed(() => AVATAR_SHADES[Math.max(0, presetIndex.value) % AVATAR_SHADES.length])
/** 用户自己给头像选的底色（avatar 为 color:#hex 时） */
const customBg = computed(() => /^color:(#[0-9a-fA-F]{6})$/.exec(props.avatar || '')?.[1] || '')
const letterBg = computed(() => customBg.value || colorOf(props.name || ''))
/** 底色跟随主色时，上面的文字 / 图案用主色上的文字颜色 */
const themed = computed(() => !isImg.value && !customBg.value)
</script>

<template>
  <span
    class="av"
    :style="{
      width: size + 'px', height: size + 'px', borderRadius: radius + 'px',
      fontSize: Math.round(size * (letters > 1 ? 0.38 : 0.46)) + 'px',
      background: isImg ? 'transparent' : preset ? presetBg : letterBg,
      '--av-bg': preset ? presetBg : undefined,
      color: themed ? 'var(--on-primary)' : undefined,
    }"
  >
    <img v-if="isImg" :src="avatar!" alt="" />
    <!-- 预设头像是矢量图，放多大都清晰；颜色见下面的 .av-svg 样式 -->
    <svg v-else-if="preset" class="av-svg" viewBox="0 0 64 64" aria-hidden="true" v-html="preset.svg" />
    <template v-else>{{ initials(name, letters) }}</template>
  </span>
</template>

<style scoped>
.av { display: inline-flex; align-items: center; justify-content: center; color: #fff; font-weight: 700; flex-shrink: 0; overflow: hidden; line-height: 1; box-shadow: inset 0 -1px 0 rgba(0,0,0,.08); }
.av img { width: 100%; height: 100%; object-fit: cover; }

/* 预设头像只用两种颜色：底色（--av-bg，主色的一档深浅）和前景色（currentColor）。各个类的含义见 avatars.ts */
.av-svg { width: 100%; height: 100%; display: block; }
.av-svg :deep(.f) { fill: currentColor; }
.av-svg :deep(.o) { fill: currentColor; opacity: .55; }
.av-svg :deep(.b) { fill: var(--av-bg); }
.av-svg :deep(.l) { fill: none; stroke: currentColor; stroke-width: 3.2; stroke-linecap: round; stroke-linejoin: round; }
.av-svg :deep(.lb) { fill: none; stroke: var(--av-bg); stroke-width: 2.6; stroke-linecap: round; stroke-linejoin: round; }
.av-svg :deep(.t) { stroke-width: 2.4; }
.av-svg :deep(.k) { stroke-width: 6.5; }
.av-svg :deep(.r) { stroke: currentColor; stroke-width: 2; stroke-linejoin: round; }
</style>
