<script setup lang="ts">
import { computed, ref } from 'vue'

/**
 * 轻量代码编辑器：行号 + Python 语法高亮 + Tab 缩进 + 回车自动缩进。
 * 实现方式：透明文字的 textarea 叠在高亮的 <pre> 上，两者字体与滚动位置保持一致。
 */
const props = withDefaults(defineProps<{ modelValue: string; height?: string; readonly?: boolean; placeholder?: string }>(), { height: '320px' })
const emit = defineEmits<{ (e: 'update:modelValue', v: string): void }>()

const ta = ref<HTMLTextAreaElement | null>(null)
const pre = ref<HTMLElement | null>(null)
const gutter = ref<HTMLElement | null>(null)

const lineCount = computed(() => (props.modelValue || '').split('\n').length)

const KEYWORDS = 'False|None|True|and|as|assert|async|await|break|class|continue|def|del|elif|else|except|finally|for|from|global|if|import|in|is|lambda|nonlocal|not|or|pass|raise|return|try|while|with|yield'
const BUILTINS = 'print|len|range|dict|list|str|int|float|bool|set|tuple|open|isinstance|enumerate|zip|map|filter|sorted|sum|min|max|abs|round|any|all|type|repr|super|Exception|ValueError|KeyError|TypeError'
const TOKEN = new RegExp(
  [
    '(#[^\\n]*)', // 1 注释
    '((?:[rRbBfFuU]{0,2})(?:"""[\\s\\S]*?"""|\'\'\'[\\s\\S]*?\'\'\'|"(?:\\\\.|[^"\\\\\\n])*"|\'(?:\\\\.|[^\'\\\\\\n])*\'))', // 2 字符串
    `\\b(${KEYWORDS})\\b`, // 3 关键字
    `\\b(${BUILTINS})\\b(?=\\s*\\()`, // 4 内置函数
    '\\b(\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)\\b', // 5 数字
    '(@[A-Za-z_][\\w.]*)', // 6 装饰器
  ].join('|'),
  'g',
)
const CLS = ['', 'c', 's', 'k', 'b', 'n', 'd']

function esc(s: string) {
  return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
}
const html = computed(() => {
  const src = props.modelValue || ''
  let out = ''
  let last = 0
  TOKEN.lastIndex = 0
  let m: RegExpExecArray | null
  while ((m = TOKEN.exec(src))) {
    if (m.index > last) out += esc(src.slice(last, m.index))
    let g = 1
    while (g < CLS.length && m[g] === undefined) g++
    out += `<span class="t-${CLS[g] || 'x'}">${esc(m[0])}</span>`
    last = m.index + m[0].length
    if (m[0].length === 0) TOKEN.lastIndex++
  }
  out += esc(src.slice(last))
  // 末尾补一个换行，保证最后一个空行也有高度
  return out + '\n'
})

function sync() {
  if (!ta.value) return
  if (pre.value) { pre.value.scrollTop = ta.value.scrollTop; pre.value.scrollLeft = ta.value.scrollLeft }
  if (gutter.value) gutter.value.scrollTop = ta.value.scrollTop
}

function apply(value: string, selStart: number, selEnd = selStart) {
  emit('update:modelValue', value)
  requestAnimationFrame(() => {
    if (!ta.value) return
    ta.value.value = value
    ta.value.selectionStart = selStart
    ta.value.selectionEnd = selEnd
    sync()
  })
}

function onKeydown(e: KeyboardEvent) {
  const el = ta.value
  if (!el || props.readonly || e.isComposing) return
  const v = el.value
  const s = el.selectionStart
  const en = el.selectionEnd
  if (e.key === 'Tab') {
    e.preventDefault()
    const ls = v.lastIndexOf('\n', s - 1) + 1
    if (s === en && !e.shiftKey) return apply(v.slice(0, s) + '    ' + v.slice(en), s + 4)
    // 多行缩进 / 反缩进
    const block = v.slice(ls, en)
    const lines = block.split('\n')
    let delta0 = 0
    let total = 0
    const next = lines.map((l, i) => {
      if (e.shiftKey) {
        const cut = l.startsWith('    ') ? 4 : l.startsWith('\t') ? 1 : (l.match(/^ {1,3}/)?.[0].length || 0)
        if (i === 0) delta0 = -cut
        total -= cut
        return l.slice(cut)
      }
      if (i === 0) delta0 = 4
      total += 4
      return '    ' + l
    }).join('\n')
    return apply(v.slice(0, ls) + next + v.slice(en), Math.max(ls, s + delta0), en + total)
  }
  if (e.key === 'Enter' && !e.metaKey && !e.ctrlKey) {
    e.preventDefault()
    const ls = v.lastIndexOf('\n', s - 1) + 1
    const line = v.slice(ls, s)
    let indent = line.match(/^[ \t]*/)?.[0] || ''
    if (/:\s*(#.*)?$/.test(line)) indent += '    '
    return apply(v.slice(0, s) + '\n' + indent + v.slice(en), s + 1 + indent.length)
  }
  if (e.key === 'Backspace' && s === en) {
    // 行首空白处按 4 空格回退
    const ls = v.lastIndexOf('\n', s - 1) + 1
    const before = v.slice(ls, s)
    if (before.length >= 4 && /^ +$/.test(before) && before.length % 4 === 0) {
      e.preventDefault()
      return apply(v.slice(0, s - 4) + v.slice(s), s - 4)
    }
  }
}

defineExpose({ focus: () => ta.value?.focus() })
</script>

<template>
  <div class="ce" :style="{ height }">
    <div ref="gutter" class="ce-gutter" aria-hidden="true">
      <div v-for="n in lineCount" :key="n">{{ n }}</div>
    </div>
    <div class="ce-main">
      <pre ref="pre" class="ce-hl" aria-hidden="true"><code v-html="html" /></pre>
      <textarea
        ref="ta"
        class="ce-ta"
        :value="modelValue"
        :readonly="readonly"
        :placeholder="placeholder"
        spellcheck="false"
        autocapitalize="off"
        autocomplete="off"
        wrap="off"
        @input="emit('update:modelValue', ($event.target as HTMLTextAreaElement).value)"
        @keydown="onKeydown"
        @scroll="sync"
      />
    </div>
  </div>
</template>

<style scoped>
.ce {
  display: flex; border-radius: 12px; overflow: hidden; background: var(--bg-code); border: 1px solid #2c3242;
  font-family: var(--mono); font-size: 12.5px; line-height: 1.65; color: #e6e9ef; min-height: 120px;
}
.ce:focus-within { border-color: var(--primary); box-shadow: var(--ring); }
.ce-gutter { flex-shrink: 0; min-width: 40px; padding: 10px 8px 10px 10px; text-align: right; color: #5f6b85; background: rgba(0, 0, 0, .18); overflow: hidden; user-select: none; }
.ce-main { position: relative; flex: 1; min-width: 0; }
.ce-hl, .ce-ta {
  position: absolute; inset: 0; margin: 0; padding: 10px 12px; border: none; font: inherit; line-height: inherit;
  white-space: pre; tab-size: 4; letter-spacing: 0; overflow: auto; box-sizing: border-box;
}
.ce-hl { pointer-events: none; overflow: hidden; color: #e6e9ef; background: transparent; }
.ce-hl code { font: inherit; }
.ce-ta { resize: none; outline: none; background: transparent; color: transparent; caret-color: #fff; -webkit-text-fill-color: transparent; }
.ce-ta::placeholder { color: #5f6b85; -webkit-text-fill-color: #5f6b85; }
.ce-ta::selection { background: rgba(88, 166, 255, .35); }
.ce-hl :deep(.t-c) { color: #7f8aa3; }
.ce-hl :deep(.t-s) { color: #a5d6a7; }
.ce-hl :deep(.t-k) { color: #c792ea; }
.ce-hl :deep(.t-b) { color: #82aaff; }
.ce-hl :deep(.t-n) { color: #f78c6c; }
.ce-hl :deep(.t-d) { color: #ffcb6b; }
</style>
