<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { RefreshCw, Download, Tags, ClipboardCheck, MessagesSquare, TableProperties, FileUp, Upload, ChevronDown, FileSpreadsheet, FileText, Pencil, Trash2, MoreHorizontal } from 'lucide-vue-next'
import { evalApi, annotationApi, downloadUrl, LABELS, LABEL_MAP, ANNOTATION_MODES, type AnnotationDataset } from '@/api/eval'
import { optionApi } from '@/api/session'
import { useAuth } from '@/stores/auth'
import Select from '@/components/ui/Select.vue'
import SearchInput from '@/components/ui/SearchInput.vue'
import Pagination from '@/components/ui/Pagination.vue'
import Empty from '@/components/ui/Empty.vue'
import Modal from '@/components/ui/Modal.vue'
import DropdownMenu, { type MenuItem } from '@/components/ui/DropdownMenu.vue'
import ReviewDrawer from '@/components/eval/ReviewDrawer.vue'
import DatasetUploadModal from '@/components/eval/DatasetUploadModal.vue'
import ScoreBadge from '@/components/eval/ScoreBadge.vue'
import { confirm, toast } from '@/components/ui/toast'
import { debounce, fmtTime, shortId } from '@/utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuth()
type Tab = 'eval' | 'session' | 'dataset' | 'table'
const TABS: Tab[] = ['eval', 'session', 'dataset', 'table']
const tab = ref<Tab>((TABS.includes(route.query.tab as Tab) ? route.query.tab : 'eval') as Tab)
watch(tab, (t) => router.replace({ query: { tab: t } }))

const agents = ref<any[]>([])
const tasks = ref<any[]>([])
const stats = ref<any>({})

// 共用筛选
const q = ref('')
const agentId = ref('')
const taskId = ref<number | ''>('')
const annotated = ref('no')
const scoreFilter = ref('')
const from = ref('')
const to = ref('')
const label = ref('')
const modeFilter = ref('')
const datasetId = ref<number | ''>('')
/** 审核表里按数据集筛选（和模式三选中的数据集分开，默认看全部） */
const tableDatasetId = ref<number | ''>('')
const page = ref(1)
const rows = ref<any[]>([])
const total = ref(0)
const loading = ref(false)

const SCORE_FILTERS = [
  { label: '全部模型分', value: '' }, { label: '模型判不及格', value: 'fail' }, { label: '模型判及格', value: 'pass' }, { label: '60 分以下', value: 'lt60' }, { label: '85 分以上', value: '85' },
]
const agentOptions = computed(() => [{ label: '全部 Agent', value: '' }, ...agents.value.map((a) => ({ label: a.name, value: a.id }))])
const taskOptions = computed(() => [{ label: '全部评测任务', value: '' }, ...tasks.value.map((t) => ({ label: t.name, value: t.id }))])
const dt = (v: string) => (v ? v.replace('T', ' ') : undefined)
/** 审核表只看上传文档的标注时，Agent / 评测任务筛选没有意义 */
const tableDatasetOnly = computed(() => tab.value === 'table' && modeFilter.value === 'dataset')

function tableFilters() {
  const ds = tableDatasetOnly.value
  return {
    mode: modeFilter.value, label: label.value, q: q.value,
    agentId: ds ? undefined : agentId.value, taskId: ds ? undefined : taskId.value || undefined, datasetId: ds ? tableDatasetId.value || undefined : undefined,
  }
}

async function load() {
  loading.value = true
  try {
    if (tab.value === 'table') {
      const r = await annotationApi.list({ ...tableFilters(), page: page.value, size: 20 })
      rows.value = r.records
      total.value = r.total
    } else if (tab.value === 'dataset') {
      const r = await annotationApi.queue({ mode: 'dataset', datasetId: datasetId.value || undefined, annotated: annotated.value, q: q.value, page: page.value, size: 20 })
      rows.value = r.records
      total.value = r.total
    } else {
      const s = scoreFilter.value
      const r = await annotationApi.queue({
        mode: tab.value, taskId: tab.value === 'eval' ? taskId.value || undefined : undefined, agentId: agentId.value, annotated: annotated.value, q: q.value,
        from: dt(from.value), to: dt(to.value), page: page.value, size: 20,
        ...(tab.value === 'eval' ? { passed: s === 'fail' ? false : s === 'pass' ? true : undefined, minScore: s === '85' ? 85 : undefined, maxScore: s === 'lt60' ? 59.99 : undefined } : {}),
      })
      rows.value = r.records
      total.value = r.total
    }
  } finally {
    loading.value = false
  }
  stats.value = await annotationApi.stats()
}
async function refresh() {
  if (tab.value === 'dataset' || tableDatasetOnly.value) await loadDatasets()
  load()
}
onMounted(async () => {
  const [a, t] = await Promise.all([optionApi.agents(), evalApi.list().catch(() => []), loadDatasets(true)])
  agents.value = a
  tasks.value = t
  load()
})
watch(tab, () => { page.value = 1; rows.value = []; current.value = null; load() })
watch([agentId, taskId, annotated, scoreFilter, from, to, label, modeFilter, datasetId, tableDatasetId], () => { page.value = 1; load() })
watch(q, debounce(() => { page.value = 1; load() }, 300))
watch(page, load)

// ---------------- 模式三：上传文档的数据集 ----------------
const datasets = ref<AnnotationDataset[]>([])
const uploadOpen = ref(false)
const canAnnotate = computed(() => auth.can('eval:annotate'))
const dataset = computed(() => datasets.value.find((d) => d.id === datasetId.value) || null)
const datasetOptions = computed(() => [
  { label: '全部数据集', value: '' },
  ...datasets.value.map((d) => ({ label: `${d.name}（${d.annotatedCount} / ${d.itemCount}）`, value: d.id })),
])
/** first：首次进入时默认选最新的数据集 */
async function loadDatasets(first = false) {
  datasets.value = await annotationApi.datasets().catch(() => [])
  if (datasetId.value !== '' && !dataset.value) datasetId.value = ''
  if (tableDatasetId.value !== '' && !datasets.value.some((d) => d.id === tableDatasetId.value)) tableDatasetId.value = ''
  if (first && datasetId.value === '' && datasets.value.length) datasetId.value = datasets.value[0].id
}
/** 当前数据集各列的名称（选了「全部数据集」时用通用名称） */
const colName = computed(() => {
  const names: Record<string, string> = { input: '问题', reply: '回复', expected: '参考答案' }
  const defs = dataset.value?.fieldDefs
  if (defs) for (const c of defs) if (c.role !== 'extra') names[c.role] = c.name
  return names
})
const hasRole = (role: string) => !dataset.value || dataset.value.fieldDefs?.some((c) => c.role === role)
const canManage = (d: AnnotationDataset) => auth.user?.id === d.creatorId || auth.can('eval:edit')
const progress = computed(() => (dataset.value?.itemCount ? Math.round((dataset.value.annotatedCount * 100) / dataset.value.itemCount) : 0))

async function onCreated(d: AnnotationDataset) {
  uploadOpen.value = false
  await loadDatasets()
  annotated.value = 'no'
  if (datasetId.value === d.id) load()
  else datasetId.value = d.id
  tab.value = 'dataset'
}
function exportDataset(format: 'xlsx' | 'csv') {
  if (!dataset.value) return
  downloadUrl(annotationApi.datasetExportUrl(dataset.value.id, format))
}
const renameOpen = ref(false)
const renameName = ref('')
function openRename() {
  renameName.value = dataset.value?.name || ''
  renameOpen.value = true
}
async function doRename() {
  if (!dataset.value || !renameName.value.trim()) return
  await annotationApi.renameDataset(dataset.value.id, renameName.value.trim())
  renameOpen.value = false
  toast.success('已重命名')
  loadDatasets()
}
async function removeDataset() {
  const d = dataset.value
  if (!d) return
  const ok = await confirm({
    title: '删除打标数据集',
    message: `将删除「${d.name}」的 ${d.itemCount} 条数据${d.annotatedCount ? `，以及所有人在上面的标注（已标注 ${d.annotatedCount} 条）` : ''}，删除后无法恢复。需要保留结果请先导出。`,
    danger: true, okText: '删除',
  })
  if (!ok) return
  const r = await annotationApi.removeDataset(d.id)
  toast.success(`已删除 ${r.items} 条数据${r.annotations ? `、${r.annotations} 条标注` : ''}`)
  datasetId.value = ''
  await loadDatasets(true)
  load()
}
const datasetMenu = computed<MenuItem[]>(() => {
  const d = dataset.value
  if (!d) return []
  const items: MenuItem[] = [
    { label: '导出 Excel（含标注）', icon: FileSpreadsheet, onClick: () => exportDataset('xlsx') },
    { label: '导出 CSV（含标注）', icon: FileText, onClick: () => exportDataset('csv') },
  ]
  if (canManage(d)) items.push({ divider: true, label: '' }, { label: '重命名', icon: Pencil, onClick: openRename }, { label: '删除数据集', icon: Trash2, danger: true, onClick: removeDataset })
  return items
})

// ---------------- 导出人工审核表 ----------------
function exportTable(format: 'xlsx' | 'csv') {
  downloadUrl(annotationApi.exportUrl({ ...tableFilters(), format }))
}
const tableExportItems: MenuItem[] = [
  { label: 'Excel', icon: FileSpreadsheet, onClick: () => exportTable('xlsx') },
  { label: 'CSV', icon: FileText, onClick: () => exportTable('csv') },
]

// ---------------- 抽屉 ----------------
// 抽屉记住正在看的那一条（而不是行号）：保存后列表会刷新，「待标注」里标完的那条会从列表里消失，
// 按行号取会跳到别的数据上，「保存并下一条」也会漏掉一条
type Target = { mode: 'eval' | 'session' | 'dataset'; evalResultId: number | null; sessionId: string | null; itemId: number | null }
const current = ref<Target | null>(null)
const openedAt = ref(-1)
const targetOf = (r: any): Target => ({ mode: r.mode, evalResultId: r.evalResultId || null, sessionId: r.sessionId || null, itemId: r.itemId || null })
const same = (r: any, c: Target) => r.mode === c.mode && (r.evalResultId || null) === c.evalResultId && (r.sessionId || null) === c.sessionId && (r.itemId || null) === c.itemId
const idx = computed(() => (current.value ? rows.value.findIndex((r) => same(r, current.value!)) : -1))
watch(idx, (i) => { if (i >= 0) openedAt.value = i })
function openRow(i: number) {
  const r = rows.value[i]
  current.value = r ? targetOf(r) : null
  openedAt.value = i
}
/** 下一条：当前这条还在列表里就取它后面那条；已经不在了（刚标完被筛掉），它原来位置上的就是下一条 */
function next() {
  openRow(idx.value >= 0 ? idx.value + 1 : openedAt.value)
}
const hasNext = computed(() => tab.value !== 'table' && (idx.value >= 0 ? idx.value < rows.value.length - 1 : openedAt.value < rows.value.length))
function onSaved() {
  load()
  if (tab.value === 'dataset') loadDatasets()
}
const searchPlaceholder = computed(() => ({ eval: '会话 ID 或标题', session: '会话 ID / 标题 / 内容', dataset: '问题、回复、参考答案或来源', table: '会话 ID、问题或意见' })[tab.value])
</script>

<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">人工打标</h1>
        <div class="page-sub">对模型会话或上传的文档进行人工打标、打分与意见反馈，形成人工审核表；可基于模型评测结果复核，也可直接基于会话内容或上传的 Excel / PDF / Word 等文档打标。</div>
      </div>
      <div class="page-actions">
        <button v-if="tab === 'dataset' && canAnnotate" class="btn btn-primary" @click="uploadOpen = true"><Upload /> 上传文档</button>
        <button class="btn" @click="refresh"><RefreshCw :class="{ spin: loading }" /> 刷新</button>
        <DropdownMenu :items="tableExportItems">
          <button class="btn" title="按「人工审核表」的筛选导出全部标注记录"><Download /> 导出审核表<ChevronDown /></button>
        </DropdownMenu>
      </div>
    </div>

    <div class="stats">
      <div class="card st"><div class="st-k">已标注</div><div class="st-v">{{ stats.total ?? 0 }}</div></div>
      <div v-for="l in LABELS" :key="l.value" class="card st"><div class="st-k">{{ l.label }}</div><div class="st-v"><span class="dot" :class="l.value" />{{ stats.labels?.[l.value] ?? 0 }}</div></div>
      <div class="card st"><div class="st-k">人工平均分</div><div class="st-v"><ScoreBadge :score="stats.avgScore" size="lg" /></div></div>
      <div class="card st" title="认可模型结论，或人工分与模型分相差 ≤15 分视为一致"><div class="st-k">与模型评测一致率</div><div class="st-v">{{ stats.agreementRate == null ? '—' : stats.agreementRate + '%' }}<span v-if="stats.comparedCount" class="unit">（{{ stats.comparedCount }} 条）</span></div></div>
    </div>

    <div class="segmented blue mode-tabs">
      <button :class="{ active: tab === 'eval' }" @click="tab = 'eval'"><ClipboardCheck /> 模式一：基于模型评测打标</button>
      <button :class="{ active: tab === 'session' }" @click="tab = 'session'"><MessagesSquare /> 模式二：直接基于会话打标</button>
      <button :class="{ active: tab === 'dataset' }" @click="tab = 'dataset'"><FileUp /> 模式三：基于上传文档打标</button>
      <button :class="{ active: tab === 'table' }" @click="tab = 'table'"><TableProperties /> 人工审核表</button>
    </div>

    <div class="row filters">
      <template v-if="tab === 'dataset'">
        <Select v-model="datasetId" :options="datasetOptions" style="width: 260px" :disabled="!datasets.length" />
        <SearchInput v-model="q" :placeholder="searchPlaceholder" width="220px" />
        <Select v-model="annotated" :options="[{ label: '待标注', value: 'no' }, { label: '已标注', value: 'yes' }, { label: '全部', value: 'all' }]" style="width: 110px" />
        <span class="spacer" />
        <DropdownMenu v-if="dataset" :items="datasetMenu">
          <button class="btn btn-sm"><MoreHorizontal /> 导出 / 管理</button>
        </DropdownMenu>
      </template>
      <template v-else>
        <SearchInput v-model="q" :placeholder="searchPlaceholder" width="220px" />
        <template v-if="!tableDatasetOnly">
          <Select v-model="agentId" :options="agentOptions" style="width: 160px" />
          <Select v-if="tab !== 'session'" v-model="taskId" :options="taskOptions" style="width: 200px" />
        </template>
        <Select v-if="tab === 'eval'" v-model="scoreFilter" :options="SCORE_FILTERS" style="width: 140px" />
        <template v-if="tab !== 'table'">
          <Select v-model="annotated" :options="[{ label: '待标注', value: 'no' }, { label: '已标注', value: 'yes' }, { label: '全部', value: 'all' }]" style="width: 110px" />
          <input v-model="from" type="datetime-local" class="input dt" title="会话时间起" />
          <span class="muted small">至</span>
          <input v-model="to" type="datetime-local" class="input dt" title="会话时间止" />
        </template>
        <template v-else>
          <Select v-model="modeFilter" :options="[{ label: '全部模式', value: '' }, { label: '基于模型评测', value: 'eval' }, { label: '直接基于会话', value: 'session' }, { label: '基于上传文档', value: 'dataset' }]" style="width: 140px" />
          <Select v-if="tableDatasetOnly" v-model="tableDatasetId" :options="datasetOptions" style="width: 220px" />
          <Select v-model="label" :options="[{ label: '全部结论', value: '' }, ...LABELS.map((l) => ({ label: l.label, value: l.value }))]" style="width: 120px" />
        </template>
      </template>
    </div>

    <!-- 模式一：基于模型评测 -->
    <div v-if="tab === 'eval'" class="table-wrap">
      <table class="table">
        <thead><tr><th>会话</th><th>Agent / 评测任务</th><th>模型评分</th><th>模型评测结论</th><th>我的标注</th><th>会话时间</th><th class="actions">操作</th></tr></thead>
        <tbody>
          <tr v-for="(r, i) in rows" :key="r.evalResultId" class="clickable" @click="openRow(i)">
            <td><div class="cell-main ellipsis" style="max-width: 220px">{{ r.title }}</div><div class="cell-sub">{{ shortId(r.sessionId) }}</div></td>
            <td><div class="small">{{ r.agentName }}</div><div class="tiny muted ellipsis" style="max-width: 180px">{{ r.taskName }}</div></td>
            <td><ScoreBadge :score="r.modelScore" /> <span class="tag tag-round" :class="r.passed ? 'tag-green' : 'tag-red'">{{ r.passed ? '及格' : '不及格' }}</span></td>
            <td class="small"><div class="clamp-2" style="max-width: 360px">{{ r.summary }}</div></td>
            <td>
              <template v-if="r.myAnnotation"><ScoreBadge :score="r.myAnnotation.score" size="sm" /> <span v-if="r.myAnnotation.label" class="tag" :class="LABEL_MAP[r.myAnnotation.label]?.tone">{{ LABEL_MAP[r.myAnnotation.label]?.label }}</span></template>
              <span v-else class="muted small nowrap">待标注</span>
              <div v-if="r.annotationCount > (r.myAnnotation ? 1 : 0)" class="tiny muted">共 {{ r.annotationCount }} 人标注</div>
            </td>
            <td class="tiny muted">{{ fmtTime(r.time) }}</td>
            <td class="actions" @click.stop><button class="btn btn-sm" :class="{ 'btn-primary': !r.myAnnotation }" @click="openRow(i)">{{ r.myAnnotation ? '查看 / 修改' : '打标' }}</button></td>
          </tr>
        </tbody>
      </table>
      <Empty v-if="!rows.length && !loading" :icon="Tags" :title="annotated === 'no' ? '没有待标注的评测结果' : '暂无评测结果'" desc="先在「Agent 评测」中执行评测任务，再对评测结果进行人工复核" />
    </div>

    <!-- 模式二：直接基于会话 -->
    <div v-if="tab === 'session'" class="table-wrap">
      <table class="table">
        <thead><tr><th>会话</th><th>用户输入 / Agent 回复</th><th>Agent / 执行模型</th><th>我的标注</th><th>会话时间</th><th class="actions">操作</th></tr></thead>
        <tbody>
          <tr v-for="(r, i) in rows" :key="r.sessionId" class="clickable" @click="openRow(i)">
            <td><div class="cell-main ellipsis" style="max-width: 220px">{{ r.title }}</div><div class="cell-sub">{{ shortId(r.sessionId) }}</div></td>
            <td class="small" style="max-width: 300px"><div class="ellipsis"><span class="muted">问：</span>{{ r.input || '—' }}</div><div class="ellipsis muted"><span>答：</span>{{ r.reply || '—' }}</div></td>
            <td><div class="small">{{ r.agentName }}</div><div class="tiny muted mono">{{ r.modelRef }}</div></td>
            <td>
              <template v-if="r.myAnnotation"><ScoreBadge :score="r.myAnnotation.score" size="sm" /> <span v-if="r.myAnnotation.label" class="tag" :class="LABEL_MAP[r.myAnnotation.label]?.tone">{{ LABEL_MAP[r.myAnnotation.label]?.label }}</span></template>
              <span v-else class="muted small nowrap">待标注</span>
              <div v-if="r.annotationCount > (r.myAnnotation ? 1 : 0)" class="tiny muted">共 {{ r.annotationCount }} 人标注</div>
            </td>
            <td class="tiny muted">{{ fmtTime(r.time) }}</td>
            <td class="actions" @click.stop><button class="btn btn-sm" :class="{ 'btn-primary': !r.myAnnotation }" @click="openRow(i)">{{ r.myAnnotation ? '查看 / 修改' : '打标' }}</button></td>
          </tr>
        </tbody>
      </table>
      <Empty v-if="!rows.length && !loading" :icon="MessagesSquare" :title="annotated === 'no' ? '没有待标注的会话' : '暂无会话'" desc="只包含已结束的会话" />
    </div>

    <!-- 模式三：基于上传文档 -->
    <template v-if="tab === 'dataset'">
      <div v-if="dataset" class="ds-bar">
        <FileSpreadsheet class="ds-ico" />
        <div class="ds-info">
          <div class="ellipsis"><span class="bold">{{ dataset.name }}</span><span v-if="dataset.fileName" class="tiny muted"> · {{ dataset.fileName }}</span></div>
          <div class="tiny muted">{{ dataset.creator?.displayName || dataset.creator?.username }} 创建于 {{ fmtTime(dataset.createdAt) }} · 共 {{ dataset.itemCount }} 条</div>
        </div>
        <div class="ds-prog">
          <div class="small"><b>{{ dataset.annotatedCount }}</b> / {{ dataset.itemCount }} 已标注<span class="tiny muted">（我标了 {{ dataset.myCount }} 条）</span></div>
          <div class="bar"><div :style="{ width: progress + '%' }" /></div>
        </div>
      </div>
      <div class="table-wrap">
        <table v-if="rows.length" class="table">
          <thead>
            <tr>
              <th style="width: 56px">#</th>
              <th v-if="hasRole('input')">{{ colName.input }}</th>
              <th v-if="hasRole('reply')">{{ colName.reply }}</th>
              <th v-if="hasRole('expected')">{{ colName.expected }}</th>
              <th>我的标注</th>
              <th class="actions">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(r, i) in rows" :key="r.itemId" class="clickable" @click="openRow(i)">
              <td><div class="mono small">{{ r.seq }}</div><div v-if="!dataset" class="tiny muted ellipsis" style="max-width: 120px" :title="r.datasetName">{{ r.datasetName }}</div></td>
              <td v-if="hasRole('input')" class="small"><div class="clamp-2" style="max-width: 300px" :class="{ muted: !r.input }">{{ r.input || '—' }}</div></td>
              <td v-if="hasRole('reply')" class="small"><div class="clamp-2" style="max-width: 380px" :class="{ muted: !r.reply }">{{ r.reply || '—' }}</div></td>
              <td v-if="hasRole('expected')" class="small"><div class="clamp-2 muted" style="max-width: 240px">{{ r.expected || '—' }}</div></td>
              <td>
                <template v-if="r.myAnnotation"><ScoreBadge :score="r.myAnnotation.score" size="sm" /> <span v-if="r.myAnnotation.label" class="tag" :class="LABEL_MAP[r.myAnnotation.label]?.tone">{{ LABEL_MAP[r.myAnnotation.label]?.label }}</span></template>
                <span v-else class="muted small nowrap">待标注</span>
                <div v-if="r.annotationCount > (r.myAnnotation ? 1 : 0)" class="tiny muted">共 {{ r.annotationCount }} 人标注</div>
              </td>
              <td class="actions" @click.stop><button class="btn btn-sm" :class="{ 'btn-primary': !r.myAnnotation }" @click="openRow(i)">{{ r.myAnnotation ? '查看 / 修改' : '打标' }}</button></td>
            </tr>
          </tbody>
        </table>
        <Empty v-else-if="!loading && !datasets.length" :icon="FileUp" title="还没有上传文档"
               desc="上传 Excel、CSV、PDF、Word 等文档，按行解析成打标数据（问题、回复、参考答案），逐条人工打分、下结论、写意见，完成后可导出带标注的表格">
          <button v-if="canAnnotate" class="btn btn-primary" style="margin-top: 12px" @click="uploadOpen = true"><Upload /> 上传文档</button>
        </Empty>
        <Empty v-else-if="!loading" :icon="Tags" :title="annotated === 'no' ? '这个数据集已经全部标注完了' : '没有符合条件的数据'"
               :desc="annotated === 'no' ? '可以把筛选换成「已标注」查看，或从「数据集」菜单导出带标注的表格' : '换个关键字或筛选条件试试'" />
      </div>
    </template>

    <!-- 人工审核表 -->
    <div v-if="tab === 'table'" class="table-wrap">
      <table class="table">
        <thead><tr><th>会话 / 数据</th><th>模式</th><th>Agent</th><th>模型分</th><th>人工分</th><th>结论</th><th>问题标签</th><th>人工意见</th><th>标注人</th><th>时间</th></tr></thead>
        <tbody>
          <tr v-for="(r, i) in rows" :key="r.id" class="clickable" @click="openRow(i)">
            <td>
              <div class="cell-main ellipsis" style="max-width: 200px">{{ r.title }}</div>
              <div v-if="r.mode === 'dataset'" class="cell-sub ellipsis" style="max-width: 200px">{{ r.datasetName }} · 第 {{ r.itemSeq }} 条</div>
              <div v-else class="cell-sub">{{ shortId(r.sessionId) }}</div>
            </td>
            <td><span class="tag" :class="ANNOTATION_MODES[r.mode]?.tone">{{ ANNOTATION_MODES[r.mode]?.label || r.mode }}</span></td>
            <td class="small">{{ r.agentName || '—' }}</td>
            <td><ScoreBadge v-if="r.mode === 'eval'" :score="r.modelScore" size="sm" /><span v-else class="muted">—</span></td>
            <td><ScoreBadge :score="r.score" size="sm" /></td>
            <td>
              <span v-if="r.label" class="tag" :class="LABEL_MAP[r.label]?.tone">{{ LABEL_MAP[r.label]?.label }}</span>
              <div v-if="r.agreeWithModel != null" class="tiny muted">{{ r.agreeWithModel ? '认可模型' : '不认可模型' }}</div>
            </td>
            <td><div class="row" style="gap: 4px; flex-wrap: wrap; max-width: 200px"><span v-for="t in r.tags" :key="t" class="tag">{{ t }}</span></div></td>
            <td class="small"><div class="clamp-2" style="max-width: 260px">{{ r.comment || '—' }}</div></td>
            <td class="small">{{ r.annotator?.displayName || r.annotator?.username }}</td>
            <td class="tiny muted">{{ fmtTime(r.updatedAt) }}</td>
          </tr>
        </tbody>
      </table>
      <Empty v-if="!rows.length && !loading" :icon="TableProperties" title="人工审核表为空" desc="在「模式一」「模式二」或「模式三」中完成打标后，记录会汇总到这里" />
    </div>
    <Pagination v-if="total > 20" v-model:page="page" :size="20" :total="total" />

    <ReviewDrawer :open="!!current" :mode="current?.mode || 'eval'" :eval-result-id="current?.evalResultId" :session-id="current?.sessionId" :item-id="current?.itemId"
                  :has-next="hasNext" @close="current = null" @saved="onSaved" @next="next" />
    <DatasetUploadModal :open="uploadOpen" @close="uploadOpen = false" @created="onCreated" />
    <Modal :open="renameOpen" title="重命名数据集" width="420px" @close="renameOpen = false">
      <div class="field" style="margin: 0"><label>名称</label><input v-model="renameName" class="input" maxlength="128" @keydown.enter="doRename" /></div>
      <template #footer>
        <button class="btn" @click="renameOpen = false">取消</button>
        <button class="btn btn-primary" :disabled="!renameName.trim()" @click="doRename">保存</button>
      </template>
    </Modal>
  </div>
</template>

<style scoped>
.table-wrap { overflow-x: auto; }
.table td.tiny, .nowrap { white-space: nowrap; }
.stats { display: grid; grid-template-columns: repeat(6, 1fr); gap: 12px; margin-bottom: 16px; }
.st { padding: 14px 16px; }
.st-k { font-size: 12px; color: var(--text-3); margin-bottom: 6px; }
.st-v { font-size: 24px; font-weight: 700; min-height: 40px; display: flex; align-items: center; gap: 8px; }
.st-v .unit { font-size: 12px; color: var(--text-3); font-weight: 500; }
.dot { width: 10px; height: 10px; border-radius: 50%; }
.dot.good { background: var(--green); }
.dot.acceptable { background: var(--primary); }
.dot.bad { background: var(--red); }
.mode-tabs { margin-bottom: 12px; flex-wrap: wrap; }
.mode-tabs button { height: 32px; padding: 0 14px; }
.filters { gap: 8px; flex-wrap: wrap; margin-bottom: 12px; }
.filters .spacer { flex: 1; }
.input.dt { width: 190px; }
.ds-bar { display: flex; align-items: center; gap: 12px; padding: 12px 14px; margin-bottom: 12px; border: 1px solid var(--border); border-radius: 12px; background: var(--bg-elev); }
.ds-ico { width: 18px; height: 18px; color: var(--primary); flex-shrink: 0; }
.ds-info { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 3px; font-size: 13px; }
.ds-prog { width: 260px; flex-shrink: 0; display: flex; flex-direction: column; gap: 6px; }
.ds-prog .bar { height: 6px; border-radius: 6px; background: var(--bg-muted); overflow: hidden; }
.ds-prog .bar > div { height: 100%; border-radius: 6px; background: var(--primary); transition: width .3s; }
</style>
