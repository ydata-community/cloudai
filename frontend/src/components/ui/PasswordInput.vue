<script setup lang="ts">
import { ref } from 'vue'
import { Eye, EyeOff } from 'lucide-vue-next'

/** 带「显示 / 隐藏」切换的密码输入框 */
withDefaults(defineProps<{
  modelValue: string
  placeholder?: string
  autocomplete?: string
  autofocus?: boolean
  /** 左侧留出图标位（配合 prefix 插槽） */
  hasPrefix?: boolean
  size?: 'md' | 'lg'
}>(), { size: 'md' })
const emit = defineEmits<{ (e: 'update:modelValue', v: string): void; (e: 'caps', on: boolean): void }>()

const show = ref(false)
function onKey(e: KeyboardEvent) {
  if (typeof e.getModifierState === 'function') emit('caps', e.getModifierState('CapsLock'))
}
</script>

<template>
  <div class="pw" :class="[size, { 'has-prefix': hasPrefix }]">
    <span v-if="hasPrefix" class="pw-prefix"><slot name="prefix" /></span>
    <input
      class="input"
      :type="show ? 'text' : 'password'"
      :value="modelValue"
      :placeholder="placeholder"
      :autocomplete="autocomplete"
      :autofocus="autofocus"
      spellcheck="false"
      autocapitalize="off"
      @input="emit('update:modelValue', ($event.target as HTMLInputElement).value)"
      @keydown="onKey"
      @keyup="onKey"
      @blur="emit('caps', false)"
    />
    <button
      type="button"
      class="pw-eye"
      :class="{ on: show }"
      :title="show ? '隐藏密码' : '显示密码'"
      :aria-label="show ? '隐藏密码' : '显示密码'"
      :aria-pressed="show"
      @click="show = !show"
    >
      <Eye v-if="show" /><EyeOff v-else />
    </button>
  </div>
</template>

<style scoped>
.pw { position: relative; display: flex; align-items: center; }
.pw .input { padding-right: 38px; }
.pw.has-prefix .input { padding-left: 36px; }
.pw.lg .input { height: 42px; font-size: 14px; border-radius: 11px; }
.pw-prefix { position: absolute; left: 12px; display: flex; pointer-events: none; color: var(--text-4); }
.pw-prefix :deep(svg) { width: 15px; height: 15px; }
.pw-eye {
  position: absolute; right: 5px; width: 28px; height: 28px; border: none; border-radius: 7px; background: transparent;
  display: flex; align-items: center; justify-content: center; color: var(--text-4); cursor: pointer; transition: background .15s, color .15s;
}
.pw-eye:hover { background: var(--bg-hover); color: var(--text-2); }
.pw-eye:focus-visible { outline: none; box-shadow: var(--ring); }
.pw-eye.on { color: var(--primary); }
.pw-eye svg { width: 16px; height: 16px; }
</style>
