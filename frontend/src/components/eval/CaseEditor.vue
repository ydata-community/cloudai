<script setup lang="ts">
import { computed, ref } from 'vue'
import { Upload, FileText, FileSpreadsheet, Sparkles, Plus, Trash2, Pencil, X, Loader2, ListChecks, Rows3, MessagesSquare, Check } from 'lucide-vue-next'
import Select from '@/components/ui/Select.vue'
import { evalApi, CASE_DOC_ACCEPT, MAX_CASES, type CaseItem } from '@/api/eval'
import { confirm, toast } from '@/components/ui/toast'

const props = defineProps<{ modelValue: CaseItem[]; modelOptions: any[]; defaultModel?: string }>()
const emit = defineEmits<{ (e: 'update:modelValue', v: CaseItem[]): void }>()

const fileEl = ref<HTMLInputElement | null>(null)
const uploading = ref(false)
const dragOver = ref(false)
const parsed = ref<any>(null)
const method = ref<'table' | 'qa' | 'gen' | 'lines'>('table')
const sheetIdx = ref(0)
const mapping = ref<{ input: number | ''; expected: number | ''; criteria: number | '' }>({ input: 0, expected: '', criteria: '' })
const gen = ref({ modelRef: '', count: 10, hint: '' })
const generating = ref(false)
const generated = ref<CaseItem[]>([])
const editing = ref(-1)

const cases = computed(() => props.modelValue)
const set = (v: CaseItem[]) => emit('update:modelValue', v)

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
    const r = await evalApi.parseDoc(f)
    parsed.value = r
    generated.value = []
    sheetIdx.value = 0
    pickSheet(0)
    method.value = r.kind === 'table' && r.sheets?.length ? 'table' : r.qa?.length ? 'qa' : r.sheets?.length && !r.text ? 'table' : 'gen'
    gen.value.modelRef = gen.value.modelRef || props.defaultModel || props.modelOptions[0]?.value || ''
  } finally {
    uploading.value = false
  }
}
function pickSheet(i: number) {
  sheetIdx.value = i
  const m = parsed.value?.sheets?.[i]?.mapping
  mapping.value = { input: m?.input ?? 0, expected: m?.expected ?? '', criteria: m?.criteria ?? '' }
}
const sheet = computed(() => parsed.value?.sheets?.[sheetIdx.value])
const sheetOptions = computed(() => (parsed.value?.sheets || []).map((s: any, i: number) => ({ label: `${s.name}（${s.totalRows} 行）`, value: i })))
const colOptions = computed(() => (sheet.value?.header || []).map((h: string, i: number) => ({ label: `${String.fromCharCode(65 + (i % 26))} 列 · ${h}`, value: i })))
const optionalCols = computed(() => [{ label: '不使用', value: '' }, ...colOptions.value])

const methods = computed(() => {
  const p = parsed.value
  if (!p) return []
  const out: { key: 'table' | 'qa' | 'gen' | 'lines'; label: string; icon: any }[] = []
  if (p.sheets?.length) out.push({ key: 'table', label: '按表格列', icon: FileSpreadsheet })
  if (p.qa?.length) out.push({ key: 'qa', label: `识别到的问答（${p.qa.length}）`, icon: MessagesSquare })
  if (p.text) out.push({ key: 'gen', label: '用模型生成', icon: Sparkles })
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

const pending = computed<CaseItem[]>(() => {
  const p = parsed.value
  if (!p) return []
  if (method.value === 'table') {
    const s = sheet.value
    if (!s || mapping.value.input === '') return []
    const mi = Number(mapping.value.input)
    const me = mapping.value.expected === '' ? -1 : Number(mapping.value.expected)
    const mc = mapping.value.criteria === '' ? -1 : Number(mapping.value.criteria)
    const off = s.headerDetected ? 2 : 1
    return s.rows.map((r: string[], i: number) => ({
      input: (r[mi] || '').trim(), expected: me >= 0 ? (r[me] || '').trim() : '', criteria: mc >= 0 ? (r[mc] || '').trim() : '',
      source: `${fileName.value} · ${s.name} 第 ${i + off} 行`,
    })).filter((c: CaseItem) => c.input)
  }
  if (method.value === 'qa') return (p.qa || []).map((q: any) => ({ input: q.input, expected: q.expected || '', criteria: '', source: `${fileName.value} · ${q.source}` }))
  if (method.value === 'lines') {
    return (p.text || '').split('\n').map((l: string) => l.replace(/^\s*(?:[-*•]|\d{1,3}[.、)）])\s*/, '').trim())
      .filter((l: string) => l.length >= 2 && !/^#+\s/.test(l))
      .map((l: string, i: number) => ({ input: l, expected: '', criteria: '', source: `${fileName.value} · 第 ${i + 1} 条` }))
  }
  return generated.value
})

async function generate() {
  if (!gen.value.modelRef) return toast.warning('请选择生成用例的模型')
  generating.value = true
  try {
    const r = await evalApi.generateCases({
      modelRef: gen.value.modelRef, text: parsed.value.text, count: Math.max(1, Math.min(50, Number(gen.value.count) || 10)),
      hint: gen.value.hint, fileName: fileName.value,
    })
    generated.value = r.cases.map((c: any) => ({ ...c, source: `${fileName.value} · 模型生成` }))
    if (r.truncated) toast.info(`文档较长，生成时只用了前 ${Math.round(r.usedChars / 10000)} 万字`)
  } finally {
    generating.value = false
  }
}

function add(replace: boolean) {
  const list = pending.value
  if (!list.length) return toast.warning('没有可加入的用例')
  const base = replace ? [] : [...cases.value]
  const room = MAX_CASES - base.length
  if (room <= 0) return toast.warning(`评测用例最多 ${MAX_CASES} 条`)
  const take = list.slice(0, room)
  set([...base, ...take])
  toast.success(`已${replace ? '替换为' : '加入'} ${take.length} 条用例${list.length > room ? `（超出 ${MAX_CASES} 条上限，其余 ${list.length - room} 条没加入）` : ''}`)
  parsed.value = null
  generated.value = []
}

// ---------------- 用例列表 ----------------
function addBlank() {
  if (cases.value.length >= MAX_CASES) return toast.warning(`评测用例最多 ${MAX_CASES} 条`)
  set([...cases.value, { input: '', expected: '', criteria: '', source: '手工添加' }])
  editing.value = cases.value.length
}
function update(i: number, k: keyof CaseItem, v: string) {
  const list = [...cases.value]
  list[i] = { ...list[i], [k]: v }
  set(list)
}
function remove(i: number) {
  const list = [...cases.value]
  list.splice(i, 1)
  set(list)
  if (editing.value === i) editing.value = -1
  else if (editing.value > i) editing.value--
}
async function clearAll() {
  if (!(await confirm({ title: '清空全部用例', message: `将移除这 ${cases.value.length} 条用例，保存任务后生效。`, danger: true, okText: '清空' }))) return
  set([])
  editing.value = -1
}
const preview = computed(() => pending.value.slice(0, 4))
</script>

<template>
  <div class="ce">
    <div class="drop" :class="{ over: dragOver, busy: uploading }" @dragover.prevent="dragOver = true" @dragleave.prevent="dragOver = false" @drop.prevent="onDrop" @click="!uploading && fileEl?.click()">
      <div class="drop-ico"><Loader2 v-if="uploading" class="spin" /><Upload v-else /></div>
      <div class="drop-text">
        <div class="bold">{{ uploading ? '正在解析…' : '上传文档，解析成评测用例' }}</div>
        <div class="tiny muted">Excel、CSV、PDF、Word（.docx）、TXT、Markdown、JSON，单个不超过 50MB；点击选择或拖到这里</div>
      </div>
      <button class="btn btn-sm" type="button" :disabled="uploading" @click.stop="fileEl?.click()">选择文件</button>
      <input ref="fileEl" type="file" :accept="CASE_DOC_ACCEPT" hidden @change="onPick" />
    </div>

    <div v-if="parsed" class="panel">
      <div class="panel-head">
        <FileSpreadsheet v-if="parsed.kind === 'table'" /><FileText v-else />
        <span class="bold ellipsis" style="max-width: 280px">{{ fileName }}</span>
        <span class="tiny muted">{{ summary }}</span>
        <button class="icon-btn" style="margin-left: auto" title="关闭" @click="parsed = null"><X /></button>
      </div>
      <div class="panel-body">
        <div class="segmented methods">
          <button v-for="m in methods" :key="m.key" type="button" :class="{ active: method === m.key }" @click="method = m.key"><component :is="m.icon" />{{ m.label }}</button>
        </div>

        <template v-if="method === 'table'">
          <div class="map">
            <div v-if="sheetOptions.length > 1" class="field"><label>工作表 / 表格</label><Select :model-value="sheetIdx" :options="sheetOptions" @update:model-value="pickSheet" /></div>
            <div class="field"><label>问题列 <span class="req">*</span></label><Select v-model="mapping.input" :options="colOptions" /></div>
            <div class="field"><label>参考答案列</label><Select v-model="mapping.expected" :options="optionalCols" /></div>
            <div class="field"><label>评分要点列</label><Select v-model="mapping.criteria" :options="optionalCols" /></div>
          </div>
          <div v-if="sheet && !sheet.headerDetected" class="hint" style="margin: -6px 0 10px">没认出表头，第一行也当作数据；如果第一行是表头，请在列名里写「问题」「参考答案」等字样后重新上传</div>
        </template>

        <template v-else-if="method === 'gen'">
          <div class="gen">
            <div class="field" style="flex: 1.4"><label>生成用的模型</label><Select v-model="gen.modelRef" :options="modelOptions" searchable placeholder="选择模型" /></div>
            <div class="field" style="width: 90px"><label>条数</label><input v-model.number="gen.count" type="number" min="1" max="50" class="input" /></div>
            <div class="field" style="flex: 2"><label>补充要求</label><input v-model="gen.hint" class="input" placeholder="可选，例如：侧重退款流程；问题口语化" /></div>
            <button class="btn btn-primary gen-btn" type="button" :disabled="generating" @click="generate"><Loader2 v-if="generating" class="spin" /><Sparkles v-else />{{ generated.length ? '重新生成' : '生成用例' }}</button>
          </div>
          <div class="hint" style="margin: -6px 0 10px">模型阅读文档后设计「问题 + 参考答案 + 评分要点」，生成后可以在下方列表里逐条修改；会消耗所选模型的额度</div>
        </template>

        <div v-else-if="method === 'lines'" class="hint" style="margin-bottom: 10px">每个非空行作为一条用例的问题（去掉行首的编号和列表符号），没有参考答案，评测时按 Agent 设定和常识判断</div>
        <div v-else class="hint" style="margin-bottom: 10px">按「问：/答：」「Q1. / A1.」「【问题】/【答案】」识别出的问答，答案作为参考答案</div>

        <div class="pv">
          <div v-for="(c, i) in preview" :key="i" class="pv-item">
            <div class="pv-q"><span class="pv-k">问</span><span class="clamp-2">{{ c.input }}</span></div>
            <div v-if="c.expected" class="pv-a"><span class="pv-k">答</span><span class="clamp-2">{{ c.expected }}</span></div>
          </div>
          <div v-if="!pending.length" class="empty-box">{{ method === 'gen' ? (generating ? '模型正在阅读文档并设计用例，通常需要几十秒…' : '选好模型后点「生成用例」') : '没有可用的数据，换一种方式或调整列对应' }}</div>
          <div v-else-if="pending.length > preview.length" class="tiny muted" style="padding: 4px 2px 0">… 共 {{ pending.length }} 条</div>
        </div>
      </div>
      <div class="panel-foot">
        <span class="small">将加入 <b>{{ pending.length }}</b> 条用例</span>
        <button v-if="cases.length" class="btn btn-sm" type="button" :disabled="!pending.length" @click="add(true)">替换现有 {{ cases.length }} 条</button>
        <button class="btn btn-sm btn-primary" type="button" :disabled="!pending.length" @click="add(false)"><Check />加入用例</button>
      </div>
    </div>

    <div class="list-head">
      <ListChecks /><span class="bold">评测用例</span><span class="muted small">{{ cases.length }} / {{ MAX_CASES }} 条</span>
      <div class="spacer" />
      <button class="btn btn-sm" type="button" @click="addBlank"><Plus />手工添加</button>
      <button v-if="cases.length" class="btn btn-sm btn-danger-ghost" type="button" @click="clearAll"><Trash2 />清空</button>
    </div>
    <div class="list">
      <template v-for="(c, i) in cases" :key="c.id ?? `n${i}`">
        <div class="row-item" :class="{ editing: editing === i }">
          <span class="seq mono">{{ i + 1 }}</span>
          <div class="cell q" @click="editing = editing === i ? -1 : i">
            <div class="clamp-2" :class="{ muted: !c.input }">{{ c.input || '（问题未填写）' }}</div>
            <div class="tiny muted ellipsis">{{ c.source || '手工添加' }}</div>
          </div>
          <div class="cell a clamp-2" :class="{ muted: !c.expected }" @click="editing = editing === i ? -1 : i">{{ c.expected || '无参考答案' }}</div>
          <div class="ops">
            <button class="icon-btn" type="button" :title="editing === i ? '收起' : '编辑'" @click="editing = editing === i ? -1 : i"><Pencil /></button>
            <button class="icon-btn danger" type="button" title="删除" @click="remove(i)"><Trash2 /></button>
          </div>
        </div>
        <div v-if="editing === i" class="editor">
          <div class="field"><label>问题 / 指令 <span class="req">*</span></label><textarea class="textarea" rows="3" :value="c.input" placeholder="发给 Agent 的问题或指令" @input="update(i, 'input', ($event.target as HTMLTextAreaElement).value)" /></div>
          <div class="form-row">
            <div class="field"><label>参考答案</label><textarea class="textarea" rows="3" :value="c.expected" placeholder="可选；评测模型以此判断准确性" @input="update(i, 'expected', ($event.target as HTMLTextAreaElement).value)" /></div>
            <div class="field"><label>评分要点</label><textarea class="textarea" rows="3" :value="c.criteria" placeholder="可选；例如：必须提到退款时效；不能承诺包邮" @input="update(i, 'criteria', ($event.target as HTMLTextAreaElement).value)" /></div>
          </div>
        </div>
      </template>
      <div v-if="!cases.length" class="empty-box" style="margin: 10px">还没有用例：上传文档解析，或点「手工添加」</div>
    </div>
  </div>
</template>

<style scoped>
.ce { margin-bottom: 14px; }
.drop { display: flex; align-items: center; gap: 12px; padding: 14px 16px; border: 1.5px dashed var(--border-strong); border-radius: 12px; cursor: pointer; transition: border-color .15s, background .15s; }
.drop:hover, .drop.over { border-color: var(--primary); background: var(--primary-soft); }
.drop.busy { cursor: progress; }
.drop-ico { width: 36px; height: 36px; border-radius: 10px; background: var(--primary-soft); color: var(--primary); display: flex; align-items: center; justify-content: center; flex-shrink: 0; }
.drop-ico svg { width: 18px; height: 18px; }
.drop-text { flex: 1; min-width: 0; font-size: 13px; display: flex; flex-direction: column; gap: 2px; }
.panel { margin-top: 12px; border: 1px solid var(--primary); border-radius: 12px; overflow: hidden; box-shadow: var(--ring); }
.panel-head { display: flex; align-items: center; gap: 8px; padding: 10px 12px; background: var(--primary-soft); font-size: 13px; }
.panel-head > svg { width: 15px; height: 15px; color: var(--primary); flex-shrink: 0; }
.panel-body { padding: 12px 14px 4px; }
.methods { margin-bottom: 12px; flex-wrap: wrap; }
.methods button svg { width: 13px; height: 13px; margin-right: 4px; vertical-align: -2px; }
.map { display: grid; grid-template-columns: repeat(auto-fit, minmax(150px, 1fr)); gap: 10px; }
.gen { display: flex; gap: 10px; align-items: flex-end; flex-wrap: wrap; }
.gen-btn { margin-bottom: 14px; height: 34px; }
.pv { border: 1px solid var(--border); border-radius: 10px; padding: 6px 10px; margin-bottom: 12px; background: var(--bg-elev); }
.pv-item { padding: 6px 0; border-bottom: 1px dashed var(--border); font-size: 12.5px; display: flex; flex-direction: column; gap: 3px; }
.pv-item:last-of-type { border-bottom: none; }
.pv-q, .pv-a { display: flex; gap: 8px; align-items: flex-start; }
.pv-a { color: var(--text-3); }
.pv-k { flex-shrink: 0; width: 18px; height: 18px; border-radius: 5px; font-size: 11px; display: inline-flex; align-items: center; justify-content: center; background: var(--primary-soft); color: var(--primary-text); font-weight: 600; }
.pv-a .pv-k { background: var(--bg-muted); color: var(--text-3); }
.panel-foot { display: flex; align-items: center; justify-content: flex-end; gap: 8px; padding: 10px 14px; border-top: 1px solid var(--border); background: var(--bg-muted); }
.panel-foot .small { margin-right: auto; color: var(--text-2); }
.list-head { display: flex; align-items: center; gap: 8px; margin: 14px 0 8px; font-size: 13px; }
.list-head > svg { width: 15px; height: 15px; color: var(--primary); }
.list-head .spacer { flex: 1; }
.list { border: 1px solid var(--border); border-radius: 12px; max-height: 380px; overflow: auto; }
.row-item { display: grid; grid-template-columns: 34px minmax(0, 1.25fr) minmax(0, 1fr) 64px; gap: 10px; align-items: center; padding: 8px 10px; border-bottom: 1px solid var(--divider, var(--border)); font-size: 12.5px; }
.row-item:last-child { border-bottom: none; }
.row-item:hover { background: var(--bg-hover); }
.row-item.editing { background: var(--primary-soft); }
.seq { color: var(--text-4); text-align: center; font-size: 12px; }
.cell { cursor: pointer; min-width: 0; display: flex; flex-direction: column; gap: 2px; }
.cell.a { color: var(--text-2); display: -webkit-box; }
.ops { display: flex; gap: 2px; justify-content: flex-end; }
.editor { padding: 12px 14px 2px; border-bottom: 1px solid var(--border); background: var(--bg-muted); }
</style>
