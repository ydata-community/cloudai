<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { diffStat, lineDiff, type DiffLine } from '@/utils/diff'

/** 提示词改动对比：统一视图，未改动的长段落自动折叠 */
const props = withDefaults(defineProps<{ oldText: string; newText: string; context?: number }>(), { context: 3 })

const lines = computed(() => lineDiff(props.oldText, props.newText))
const stat = computed(() => diffStat(lines.value))

type Row = { kind: 'line'; line: DiffLine } | { kind: 'fold'; id: number; count: number; lines: DiffLine[] }
const opened = ref<Set<number>>(new Set())
watch(lines, () => { opened.value = new Set() })

const rows = computed<Row[]>(() => {
  const ls = lines.value
  const keep = new Uint8Array(ls.length)
  ls.forEach((l, i) => {
    if (l.type === 'same') return
    for (let k = Math.max(0, i - props.context); k <= Math.min(ls.length - 1, i + props.context); k++) keep[k] = 1
  })
  const out: Row[] = []
  let i = 0
  while (i < ls.length) {
    if (keep[i] || ls[i].type !== 'same') { out.push({ kind: 'line', line: ls[i] }); i++; continue }
    let j = i
    while (j < ls.length && !keep[j] && ls[j].type === 'same') j++
    const chunk = ls.slice(i, j)
    // 很短的未改动段落直接展示，不值得折叠
    if (chunk.length <= 2 || opened.value.has(i)) chunk.forEach((l) => out.push({ kind: 'line', line: l }))
    else out.push({ kind: 'fold', id: i, count: chunk.length, lines: chunk })
    i = j
  }
  return out
})
function open(id: number) {
  const s = new Set(opened.value)
  s.add(id)
  opened.value = s
}
defineExpose({ stat })
</script>

<template>
  <div class="pd">
    <div class="pd-head">
      <span class="pd-add">+{{ stat.add }}</span>
      <span class="pd-del">−{{ stat.del }}</span>
      <span class="muted">行</span>
      <span v-if="!stat.add && !stat.del" class="muted">· 内容没有变化</span>
      <div class="spacer" />
      <slot name="extra" />
    </div>
    <div class="pd-body">
      <template v-for="(r, i) in rows" :key="i">
        <button v-if="r.kind === 'fold'" class="pd-fold" @click="open(r.id)">⋯ 展开 {{ r.count }} 行未改动的内容</button>
        <div v-else class="pd-line" :class="r.line.type">
          <span class="pd-no">{{ r.line.a ?? '' }}</span>
          <span class="pd-no">{{ r.line.b ?? '' }}</span>
          <span class="pd-sign">{{ r.line.type === 'add' ? '+' : r.line.type === 'del' ? '−' : '' }}</span>
          <span class="pd-text">{{ r.line.text || ' ' }}</span>
        </div>
      </template>
    </div>
  </div>
</template>

<style scoped>
.pd { border: 1px solid var(--border); border-radius: 12px; overflow: hidden; background: var(--bg-elev); }
.pd-head { display: flex; align-items: center; gap: 8px; padding: 7px 12px; border-bottom: 1px solid var(--divider); background: var(--bg-muted); font-size: 12px; }
.pd-add { color: var(--green-text); font-weight: 700; font-family: var(--mono); }
.pd-del { color: var(--red-text); font-weight: 700; font-family: var(--mono); }
.pd-body { max-height: 46vh; overflow: auto; font-family: var(--mono); font-size: 12.5px; line-height: 1.65; padding: 4px 0; }
.pd-line { display: flex; align-items: flex-start; min-width: 0; }
.pd-no { width: 38px; flex-shrink: 0; padding-right: 8px; text-align: right; color: var(--text-4); user-select: none; font-size: 11.5px; }
.pd-sign { width: 16px; flex-shrink: 0; text-align: center; user-select: none; font-weight: 700; }
.pd-text { flex: 1; min-width: 0; white-space: pre-wrap; word-break: break-word; padding-right: 12px; }
.pd-line.add { background: var(--green-soft); }
.pd-line.add .pd-sign, .pd-line.add .pd-text { color: var(--green-text); }
.pd-line.del { background: var(--red-soft); }
.pd-line.del .pd-sign, .pd-line.del .pd-text { color: var(--red-text); }
.pd-line.del .pd-text { text-decoration: line-through; text-decoration-color: color-mix(in srgb, var(--red-text) 40%, transparent); }
.pd-fold { display: block; width: 100%; padding: 3px 12px 3px 92px; border: none; background: var(--bg-muted); color: var(--text-3); font-size: 12px; text-align: left; cursor: pointer; font-family: inherit; }
.pd-fold:hover { color: var(--primary); }
</style>
