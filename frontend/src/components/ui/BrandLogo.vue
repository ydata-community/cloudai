<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { LOGO_FILES, contentTint, navTint, tintedLogo, type LogoKind } from '@/utils/logoTint'

/**
 * CloudAI 的 logo，颜色跟随当前配色。
 *   kind：mark 是方形小图标，hero 是登录页的大图
 *   tone：nav 用在导航栏里（主色铺底时用搭配色），content 用在内容区（用主色）
 */
const props = withDefaults(defineProps<{ kind?: LogoKind; tone?: 'content' | 'nav'; alt?: string }>(), { kind: 'mark', tone: 'content', alt: '' })

const src = ref('')
let seq = 0
let timer: ReturnType<typeof setTimeout> | undefined

function render(hex: string, wait: number) {
  clearTimeout(timer)
  timer = setTimeout(async () => {
    const mine = ++seq
    try {
      const url = await tintedLogo(props.kind, hex)
      if (mine === seq) src.value = url
    } catch {
      // 着色不了（极少见，比如 canvas 被禁用）就显示原图
      if (mine === seq) src.value = LOGO_FILES[props.kind]
    }
  }, wait)
}
// 第一次立即着色；之后颜色连续变化（拖动取色器）时稍等一下再算
watch(() => (props.tone === 'nav' ? navTint.value : contentTint.value), (hex, old) => render(hex, old === undefined ? 0 : 90), { immediate: true })
onBeforeUnmount(() => clearTimeout(timer))
</script>

<template>
  <!-- 着色完成前先占位不显示，避免先闪一下原来的蓝色 -->
  <img :src="src || LOGO_FILES[kind]" :alt="alt" :style="src ? undefined : { visibility: 'hidden' }" />
</template>
