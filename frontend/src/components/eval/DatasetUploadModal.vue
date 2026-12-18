<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Upload, FileText, FileSpreadsheet, Loader2, Rows3, MessagesSquare, Check, RefreshCw } from 'lucide-vue-next'
import Modal from '@/components/ui/Modal.vue'
import Select from '@/components/ui/Select.vue'
import { annotationApi, CASE_DOC_ACCEPT, MAX_DATASET_ITEMS, type AnnotationDataset, type DatasetColumn, type DatasetItemInput } from '@/api/eval'
import { toast } from '@/components/ui/toast'

const props = defineProps<{ open: boolean }>()
const emit = defineEmits<{ (e: 'close'): void; (e: 'created', d: AnnotationDataset): void }>()

type Role = 'input' | 'reply' | 'expected'
const ROLE_LABEL: Record<Role, string> = { input: '问题', reply: '回复', expected: '参考答案' }

const fileEl = ref<HTMLInputElement | null>(null)
const uploading = ref(false)
const dragOver = ref(false)
const parsed = ref<any>(null)
const method = ref<'table' | 'qa' | 'lines'>('table')
const sheetIdx = ref(0)
const firstRowHeader = ref(true)
const mapping = ref<Record<Role, number | ''>>({ input: '', reply: '', expected: '' })
const extraOff = ref<number[]>([])
const name = ref('')
const saving = ref(false)

watch(() => props.open, (v) => { if (v) reset() })
function reset() {
  parsed.value = null
  name.value = ''
  method.value = 'table'
  extraOff.value = []
}

// ---------------- 上传与解析 ----------------
async function onPick(e: Event) {
  const f = (e.target as HTMLInputElement).files?.[0]
  ;(e.target as HTMLInputElement).value = ''
  if (f) await parse(f)
}
async function onDrop(e: DragEvent) {
  dragOver.value = false
  const f = e.dataTransfer?.files?.[0]
  if (f) await parse(f)
}
async function parse(f: File) {
  if (f.size > 50 * 1024 * 1024) return toast.warning('文件不能超过 50MB')
  uploading.value = true
  try {
    const r = await annotationApi.parseDataset(f)
    parsed.value = r
    name.value = String(r.fileName || f.name).replace(/\.[^.]+$/, '').slice(0, 128)
    // 表格文件按列；文本文档优先用识别出的问答，其次是文档里的表格，最后每行一条
    method.value = r.kind === 'table' && r.sheets?.length ? 'table' : r.qa?.length ? 'qa' : r.sheets?.length ? 'table' : 'lines'
    pickSheet(0)
  } finally {
    uploading.value = false
  }
}

// ---------------- 表格：表头与列对应 ----------------
const KEYS: Record<Role, string[]> = {
  expected: ['参考答案', '标准答案', '正确答案', '期望答案', '期望回复', '期望输出', '预期结果', '预期', '期望', 'expected', 'reference', 'groundtruth', 'golden'],
  input: ['用户问题', '用户输入', '测试问题', '问题', '提问', '问句', '题目', '输入', '指令', 'query', 'question', 'prompt', 'input', 'instruction', 'user'],
  reply: ['agent回复', '模型回复', '机器人回复', '客服回复', 'ai回复', '回复内容', '回复', '回答', '答复', '答案', '模型输出', '输出', 'response', 'reply', 'answer', 'output', 'assistant', 'bot'],
}
const norm = (h: string) => String(h || '').toLowerCase().replace(/[\s_\-:：*()（）[\]【】]/g, '')
function score(h: string, role: Role) {
  const n = norm(h)
  if (!n) return 0
  let best = 0
  KEYS[role].forEach((k, i) => {
    if (n === k) best = Math.max(best, 300 - i)
    else if (n.startsWith(k) || n.endsWith(k)) best = Math.max(best, 200 - i)
    else if (!/^[a-z]+$/.test(k) && n.includes(k)) best = Math.max(best, 100 - i)
  })
  return best
}
function guess(header: string[]) {
  const m: Record<Role, number | ''> = { input: '', reply: '', expected: '' }
  const cands: { r: Role; i: number; s: number }[] = []
  ;(['input', 'reply', 'expected'] as Role[]).forEach((r) => header.forEach((h, i) => { const s = score(h, r); if (s) cands.push({ r, i, s }) }))
  cands.sort((a, b) => b.s - a.s)
  const taken = new Set<number>()
  for (const c of cands) {
    if (m[c.r] !== '' || taken.has(c.i)) continue
    m[c.r] = c.i
    taken.add(c.i)
  }
  if (m.input === '' && m.reply === '') {
    if (header.length >= 2) { m.input = 0; m.reply = 1 } else m.reply = 0
  }
  return m
}
/** 解析器没认出表头时，第一行都是短文字且有「问题 / 回复」这类列名，就当表头 */
function looksLikeHeader(row: string[]) {
  if (!row?.length || row.some((c) => String(c || '').length > 30)) return false
  return row.some((c) => (['input', 'reply', 'expected'] as Role[]).some((r) => score(c, r) >= 200))
}

const sheet = computed(() => parsed.value?.sheets?.[sheetIdx.value])
function pickSheet(i: number) {
  sheetIdx.value = i
  const s = parsed.value?.sheets?.[i]
  firstRowHeader.value = !!s && (s.headerDetected || looksLikeHeader(s.rows[0]))
  remap()
}
function remap() {
  extraOff.value = []
  mapping.value = table.value ? guess(table.value.header) : { input: '', reply: '', expected: '' }
}
watch(firstRowHeader, remap)

/** 按「第一行是不是表头」整理出的表头和数据行；offset：数据第 1 行在文件里是第几行 */
const table = computed(() => {
  const s = sheet.value
  if (!s) return null
  const width = s.header.length
  const cols = (n: number) => Array.from({ length: n }, (_, i) => `列${i + 1}`)
  if (s.headerDetected) {
    return firstRowHeader.value
      ? { header: s.header as string[], rows: s.rows as string[][], offset: 2, named: true }
      : { header: cols(width), rows: [s.header, ...s.rows] as string[][], offset: 1, named: false }
  }
  return firstRowHeader.value && s.rows.length > 1
    ? { header: (s.rows[0] as string[]).map((h, i) => String(h || '').trim() || `列${i + 1}`), rows: s.rows.slice(1) as string[][], offset: 2, named: true }
    : { header: s.header as string[], rows: s.rows as string[][], offset: 1, named: false }
})
const sheetOptions = computed(() => (parsed.value?.sheets || []).map((s: any, i: number) => ({ label: `${s.name}（${s.totalRows} 行）`, value: i })))
function letter(i: number) {
  let s = ''
  for (let n = i + 1; n > 0; n = Math.floor((n - 1) / 26)) s = String.fromCharCode(65 + ((n - 1) % 26)) + s
  return s
}
/** 有表头：「客服回复（C 列）」；没有表头：「C 列：第一行的内容…」 */
function colLabel(i: number) {
  const t = table.value
  if (!t) return ''
  if (t.named) return `${t.header[i]}（${letter(i)} 列）`
  const v = String(t.rows[0]?.[i] ?? '').replace(/\s+/g, ' ').trim()
  return `${letter(i)} 列${v ? '：' + (v.length > 16 ? v.slice(0, 16) + '…' : v) : ''}`
}
const colOptions = computed(() => [{ label: '不使用', value: '' }, ...(table.value?.header || []).map((_, i) => ({ label: colLabel(i), value: i }))])
function setRole(role: Role, v: number | '') {
  const m = { ...mapping.value, [role]: v }
  if (v !== '') (Object.keys(m) as Role[]).forEach((r) => { if (r !== role && m[r] === v) m[r] = '' })
  mapping.value = m
}
const mapped = computed(() => new Set((Object.values(mapping.value).filter((v) => v !== '') as number[])))
const extraCols = computed(() => (table.value?.header || []).map((_, i) => i).filter((i) => !mapped.value.has(i)))
const extraOn = computed(() => extraCols.value.filter((i) => !extraOff.value.includes(i)))
function toggleExtra(i: number) {
  extraOff.value = extraOff.value.includes(i) ? extraOff.value.filter((x) => x !== i) : [...extraOff.value, i]
}

const methods = computed(() => {
  const p = parsed.value
  if (!p) return []
  const out: { key: 'table' | 'qa' | 'lines'; label: string; icon: any }[] = []
  if (p.sheets?.length) out.push({ key: 'table', label: '按表格列', icon: FileSpreadsheet })
  if (p.qa?.length) out.push({ key: 'qa', label: `识别到的问答（${p.qa.length}）`, icon: MessagesSquare })
  if (p.text) out.push({ key: 'lines', label: '每行一条', icon: Rows3 })
  return out
})
const fileName = computed(() => parsed.value?.fileName || '文档')
const summary = computed(() => {
  const p = parsed.value
  if (!p) return ''
  const parts: string[] = []
  if (p.pages) parts.push(`${p.pages} 页`)
  if (p.chars) parts.push(`${p.chars >= 10000 ? (p.chars / 10000).toFixed(1) + ' 万' : p.chars} 字`)
  if (p.sheets?.length) parts.push(`${p.sheets.length} 个表格，共 ${p.sheets.reduce((n: number, s: any) => n + s.totalRows, 0)} 行`)
  if (p.truncated) parts.push('内容较长，只读取了前 20 万字')
  return parts.join(' · ')
})

// ---------------- 生成的数据 ----------------
const idx = (v: number | '') => (v === '' ? -1 : Number(v))
const pending = computed<DatasetItemInput[]>(() => {
  const p = parsed.value
  if (!p) return []
  if (method.value === 'table') {
    const t = table.value
    const s = sheet.value
    if (!t || !s) return []
    const mi = idx(mapping.value.input), mr = idx(mapping.value.reply), me = idx(mapping.value.expected)
    if (mi < 0 && mr < 0) return []
    return t.rows.map((r, i) => ({
      input: mi >= 0 ? String(r[mi] || '').trim() : '',
      reply: mr >= 0 ? String(r[mr] || '').trim() : '',
      expected: me >= 0 ? String(r[me] || '').trim() : '',
      extra: extraOn.value.map((c) => String(r[c] || '').trim()),
      source: `${fileName.value} · ${s.name} 第 ${i + t.offset} 行`,
    })).filter((x) => x.input || x.reply)
  }
  if (method.value === 'qa') {
    return (p.qa || []).map((q: any) => ({ input: q.input, reply: q.expected || '', source: `${fileName.value} · ${q.source}` }))
  }
  return String(p.text || '').split('\n').map((l) => l.replace(/^\s*(?:[-*•]|\d{1,3}[.、)）])\s*/, '').trim())
    .filter((l) => l.length >= 2 && !/^#+\s/.test(l) && !/^【表格\d+】$/.test(l) && !/^\|?[\s:|-]+\|?$/.test(l))
    .map((l, i) => ({ reply: l, source: `${fileName.value} · 第 ${i + 1} 条` }))
})
const columns = computed<DatasetColumn[]>(() => {
  if (method.value === 'qa') return [{ role: 'input', name: '问题' }, { role: 'reply', name: '回答' }]
  if (method.value === 'lines') return [{ role: 'reply', name: '内容' }]
  const t = table.value
  if (!t) return []
  const out: DatasetColumn[] = []
  ;(['input', 'reply', 'expected'] as Role[]).forEach((r) => {
    const i = idx(mapping.value[r])
    if (i >= 0) out.push({ role: r, name: t.named ? t.header[i] : ROLE_LABEL[r] })
  })
  extraOn.value.forEach((i) => out.push({ role: 'extra', name: t.header[i] }))
  return out
})
const preview = computed(() => pending.value.slice(0, 4))
const totalRows = computed(() => (method.value === 'table' ? sheet.value?.totalRows || 0 : 0))
const tooMany = computed(() => pending.value.length > MAX_DATASET_ITEMS)
const named = (r: Role) => columns.value.find((c) => c.role === r)?.name || ROLE_LABEL[r]

async function create() {
  const items = pending.value.slice(0, MAX_DATASET_ITEMS)
  if (!items.length) return toast.warning('没有可打标的数据')
  if (!name.value.trim()) return toast.warning('请填写数据集名称')
  saving.value = true
  try {
    const d = await annotationApi.createDataset({ name: name.value.trim(), fileName: fileName.value, columns: columns.value, items })
    toast.success(`已创建「${d.name}」，共 ${d.itemCount} 条`)
    emit('created', d)
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <Modal :open="open" title="上传文档打标" subtitle="把 Excel、CSV、PDF、Word 等文档按行解析成打标数据，对应好「问题」和「回复」后逐条人工打分、下结论；完成后可以导出带标注的表格。"
         width="780px" @close="emit('close')">
    <div v-if="!parsed" class="drop" :class="{ over: dragOver, busy: uploading }" @dragover.prevent="dragOver = true" @dragleave.prevent="dragOver = false"
         @drop.prevent="onDrop" @click="!uploading && fileEl?.click()">
      <div class="drop-ico"><Loader2 v-if="uploading" class="spin" /><Upload v-else /></div>
      <div class="bold">{{ uploading ? '正在解析…' : '点击选择文件，或拖到这里' }}</div>
      <div class="tiny muted">Excel（.xlsx / .xls）、CSV、PDF、Word（.docx）、TXT、Markdown、JSON，单个不超过 50MB，最多 {{ MAX_DATASET_ITEMS }} 条</div>
      <input ref="fileEl" type="file" :accept="CASE_DOC_ACCEPT" hidden @change="onPick" />
    </div>

    <template v-else>
      <div class="file">
        <FileSpreadsheet v-if="parsed.kind === 'table'" /><FileText v-else />
        <span class="bold ellipsis" style="max-width: 320px">{{ fileName }}</span>
        <span class="tiny muted ellipsis">{{ summary }}</span>
        <button class="btn btn-sm btn-ghost" style="margin-left: auto" :disabled="uploading" @click="fileEl?.click()"><RefreshCw />换一个文件</button>
        <input ref="fileEl" type="file" :accept="CASE_DOC_ACCEPT" hidden @change="onPick" />
      </div>

      <div v-if="methods.length > 1" class="segmented methods">
        <button v-for="m in methods" :key="m.key" type="button" :class="{ active: method === m.key }" @click="method = m.key"><component :is="m.icon" />{{ m.label }}</button>
      </div>

      <template v-if="method === 'table' && table">
        <div class="row" style="gap: 12px; margin-bottom: 10px; flex-wrap: wrap">
          <div v-if="sheetOptions.length > 1" class="field" style="margin: 0; width: 260px"><label>工作表 / 表格</label><Select :model-value="sheetIdx" :options="sheetOptions" @update:model-value="pickSheet" /></div>
          <label class="check"><input v-model="firstRowHeader" type="checkbox" /> 第一行是表头</label>
        </div>
        <div class="map">
          <div class="field"><label>问题列</label><Select :model-value="mapping.input" :options="colOptions" @update:model-value="setRole('input', $event)" /></div>
          <div class="field"><label>回复列（要打标的内容）</label><Select :model-value="mapping.reply" :options="colOptions" @update:model-value="setRole('reply', $event)" /></div>
          <div class="field"><label>参考答案列</label><Select :model-value="mapping.expected" :options="colOptions" @update:model-value="setRole('expected', $event)" /></div>
        </div>
        <div v-if="mapping.input === '' && mapping.reply === ''" class="notice notice-warn" style="margin-bottom: 10px">「问题」和「回复」至少要对应一列</div>
        <div v-if="extraCols.length" class="extras">
          <span class="tiny muted">其他列（打标时作为参考信息显示，导出时原样带上；点一下可以不要）</span>
          <div class="chips">
            <button v-for="i in extraCols" :key="i" type="button" class="chip" :class="{ on: !extraOff.includes(i) }" @click="toggleExtra(i)">
              <Check v-if="!extraOff.includes(i)" />{{ table.named ? table.header[i] : colLabel(i) }}
            </button>
          </div>
        </div>
      </template>
      <div v-else-if="method === 'qa'" class="hint">按「问：/答：」「Q1. / A1.」「【问题】/【答案】」识别出的问答：问题作为「问题」，答案作为要打标的「回复」</div>
      <div v-else-if="method === 'lines'" class="hint">每个非空行作为一条要打标的内容（去掉行首的编号和列表符号）</div>

      <div class="pv">
        <div v-for="(c, i) in preview" :key="i" class="pv-item">
          <div v-if="c.input" class="pv-q"><span class="pv-k" :title="named('input')">问</span><span class="clamp-2">{{ c.input }}</span></div>
          <div v-if="c.reply" class="pv-r"><span class="pv-k" :title="named('reply')">答</span><span class="clamp-2">{{ c.reply }}</span></div>
          <div v-if="c.expected" class="pv-e"><span class="pv-k" :title="named('expected')">参</span><span class="clamp-2">{{ c.expected }}</span></div>
        </div>
        <div v-if="!pending.length" class="empty-box">没有可用的数据，换一种方式或调整列对应</div>
        <div v-else-if="pending.length > preview.length" class="tiny muted" style="padding: 4px 2px 0">… 共 {{ pending.length }} 条</div>
      </div>
      <div v-if="tooMany || totalRows > MAX_DATASET_ITEMS" class="notice notice-warn" style="margin-bottom: 10px">
        一个数据集最多 {{ MAX_DATASET_ITEMS }} 条，只会创建前 {{ MAX_DATASET_ITEMS }} 条；更多的数据请拆成几个文件分别上传
      </div>

      <div class="field" style="margin-bottom: 0"><label>数据集名称</label><input v-model="name" class="input" maxlength="128" placeholder="例如：11 月客服回复抽检" /></div>
    </template>

    <template #footer>
      <span v-if="parsed" class="small muted" style="margin-right: auto">将创建 <b class="t">{{ Math.min(pending.length, MAX_DATASET_ITEMS) }}</b> 条打标数据</span>
      <button class="btn" @click="emit('close')">取消</button>
      <button class="btn btn-primary" :disabled="!parsed || !pending.length || saving" @click="create"><Loader2 v-if="saving" class="spin" /><Check v-else />创建数据集</button>
    </template>
  </Modal>
</template>

<style scoped>
.drop { display: flex; flex-direction: column; align-items: center; gap: 6px; padding: 34px 16px; border: 1.5px dashed var(--border-strong); border-radius: 14px; cursor: pointer; text-align: center; transition: border-color .15s, background .15s; font-size: 13px; }
.drop:hover, .drop.over { border-color: var(--primary); background: var(--primary-soft); }
.drop.busy { cursor: progress; }
.drop-ico { width: 44px; height: 44px; border-radius: 12px; background: var(--primary-soft); color: var(--primary); display: flex; align-items: center; justify-content: center; margin-bottom: 4px; }
.drop-ico svg { width: 20px; height: 20px; }
.file { display: flex; align-items: center; gap: 8px; padding: 9px 12px; border-radius: 10px; background: var(--primary-soft); font-size: 13px; margin-bottom: 12px; min-width: 0; }
.file > svg { width: 15px; height: 15px; color: var(--primary); flex-shrink: 0; }
.methods { margin-bottom: 12px; flex-wrap: wrap; }
.methods button svg { width: 13px; height: 13px; margin-right: 4px; vertical-align: -2px; }
.check { display: inline-flex; align-items: center; gap: 6px; font-size: 13px; color: var(--text-2); cursor: pointer; margin-top: 18px; }
.map { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; }
.extras { margin: -2px 0 12px; display: flex; flex-direction: column; gap: 6px; }
.chips { display: flex; flex-wrap: wrap; gap: 6px; }
.chip { display: inline-flex; align-items: center; gap: 4px; height: 26px; padding: 0 10px; border: 1px solid var(--border); border-radius: 999px; background: var(--bg-elev); color: var(--text-3); cursor: pointer; font-size: 12px; }
.chip svg { width: 12px; height: 12px; }
.chip.on { border-color: var(--primary); background: var(--primary-soft); color: var(--primary-text); }
.hint { font-size: 12.5px; color: var(--text-3); margin-bottom: 10px; line-height: 1.6; }
.pv { border: 1px solid var(--border); border-radius: 10px; padding: 6px 10px; margin-bottom: 12px; background: var(--bg-elev); max-height: 260px; overflow: auto; }
.pv-item { padding: 7px 0; border-bottom: 1px dashed var(--border); font-size: 12.5px; display: flex; flex-direction: column; gap: 3px; }
.pv-item:last-of-type { border-bottom: none; }
.pv-q, .pv-r, .pv-e { display: flex; gap: 8px; align-items: flex-start; }
.pv-r, .pv-e { color: var(--text-2); }
.pv-e { color: var(--text-3); }
.pv-k { flex-shrink: 0; width: 18px; height: 18px; border-radius: 5px; font-size: 11px; display: inline-flex; align-items: center; justify-content: center; background: var(--bg-muted); color: var(--text-3); font-weight: 600; }
.pv-q .pv-k { background: var(--primary-soft); color: var(--primary-text); }
.pv-r .pv-k { background: var(--primary); color: #fff; }
.t { color: var(--text); }
</style>
