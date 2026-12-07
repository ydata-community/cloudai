<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import {
  RefreshCw, Plus, Play, Pause, Zap, Trash2, IterationCw, Loader2, ClipboardCheck, ArrowRight, UserCheck, History, ChevronRight,
  Check, X, Undo2, AlertTriangle, Pencil, GitCompare, Sparkles, FileSearch, Wand2, BadgeCheck,
} from 'lucide-vue-next'
import { rsiApi, RSI_STATUS, RSI_STAGE, RSI_TRIGGER } from '@/api/rsi'
import { useAuth } from '@/stores/auth'
import SearchInput from '@/components/ui/SearchInput.vue'
import Empty from '@/components/ui/Empty.vue'
import Drawer from '@/components/ui/Drawer.vue'
import Pagination from '@/components/ui/Pagination.vue'
import MarkdownView from '@/components/ui/MarkdownView.vue'
import AgentAvatar from '@/components/ui/AgentAvatar.vue'
import ScoreBadge from '@/components/eval/ScoreBadge.vue'
import RsiTaskModal from '@/components/rsi/RsiTaskModal.vue'
import PromptDiff from '@/components/rsi/PromptDiff.vue'
import { confirm, toast } from '@/components/ui/toast'
import { debounce, fmtTime } from '@/utils/format'

const auth = useAuth()
const router = useRouter()
// 自迭代会改 Agent 的提示词：管理任务需要同时具备评测编辑与 Agent 编辑权限
const canEdit = computed(() => auth.can('eval:edit') && auth.can('agent:edit'))
const canApply = computed(() => auth.can('agent:edit'))

const q = ref('')
const rows = ref<any[]>([])
const loading = ref(false)
const loaded = ref(false)

async function load() {
  loading.value = true
  try { rows.value = await rsiApi.list(q.value) } finally { loading.value = false; loaded.value = true }
}
onMounted(load)
watch(q, debounce(load, 300))

// 有任务在迭代时自动刷新（列表与打开的迭代记录）
let timer: any
watch(rows, (r) => {
  clearTimeout(timer)
  if (r.some((x) => x.running)) timer = setTimeout(async () => { await load(); if (cur.value) loadRuns(true) }, 4000)
})
onUnmounted(() => clearTimeout(timer))

const stats = computed(() => ({
  total: rows.value.length,
  enabled: rows.value.filter((t) => t.enabled).length,
  pending: rows.value.reduce((n, t) => n + (t.pending || 0), 0),
  applied: rows.value.reduce((n, t) => n + (t.applied || 0), 0),
}))

// ------------------------------------------------------------ 任务操作
const editOpen = ref(false)
const editing = ref<any>(null)
function edit(t?: any) { editing.value = t || null; editOpen.value = true }

async function run(t: any) {
  if (t.pending) return openRuns(t)
  await rsiApi.run(t.id)
  toast.success(t.runEvalFirst ? '已开始迭代：先执行评测，再优化提示词' : '已开始迭代')
  await load()
  if (cur.value?.id === t.id) loadRuns(true)
}
async function toggle(t: any) {
  await rsiApi.enable(t.id, !t.enabled)
  toast.success(t.enabled ? '已暂停定时迭代' : '已启用定时迭代')
  load()
}
async function remove(t: any) {
  if (!(await confirm({ title: `删除自迭代任务「${t.name}」？`, message: '迭代记录会一并删除；已经保存到 Agent 的版本不受影响。', danger: true, okText: '删除' }))) return
  await rsiApi.remove(t.id)
  toast.success('已删除')
  if (cur.value?.id === t.id) cur.value = null
  load()
}

const CRON_LABEL: Record<string, string> = { hourly: '每小时', daily: '每天', workday: '工作日', weekly: '每周', monthly: '每月', cron: '自定义' }
function period(t: any) {
  const p = String(t.cron || '').split(' ')
  const hm = `${String(p[1] ?? '').padStart(2, '0')}:${String(p[0] ?? '').padStart(2, '0')}`
  switch (t.cronMode) {
    case 'hourly': return `每小时第 ${p[0]} 分`
    case 'daily': return `每天 ${hm}`
    case 'workday': return `工作日 ${hm}`
    case 'weekly': return `每周${(p[4] || '').split(',').map((d: string) => '日一二三四五六'[Number(d)] || d).join('、')} ${hm}`
    case 'monthly': return `每月 ${p[2]} 日 ${hm}`
    default: return CRON_LABEL.cron
  }
}

// ------------------------------------------------------------ 迭代记录
const cur = ref<any>(null)
const runs = ref<any[]>([])
const runTotal = ref(0)
const runPage = ref(1)
const runSize = 10
const runsLoading = ref(false)
const openId = ref<number | null>(null)
const detail = ref<any>(null)
const detailLoading = ref(false)
const acting = ref(false)
const editingPrompt = ref(false)
const draft = ref('')
const view = ref<'diff' | 'new' | 'old'>('diff')

async function openRuns(t: any) {
  cur.value = t
  runPage.value = 1
  openId.value = null
  detail.value = null
  await loadRuns()
  // 有待确认的提案时直接展开它
  const first = runs.value.find((r) => r.status === 'pending') || runs.value.find((r) => r.status === 'running')
  if (first) toggleRun(first)
}
async function loadRuns(silent = false) {
  if (!cur.value) return
  if (!silent) runsLoading.value = true
  try {
    const r = await rsiApi.runs(cur.value.id, runPage.value, runSize)
    runs.value = r.records
    runTotal.value = r.total
    const fresh = rows.value.find((x) => x.id === cur.value.id)
    if (fresh) cur.value = fresh
    // 正在查看的记录状态变了（如迭代完成）就刷新详情
    const o = runs.value.find((x) => x.id === openId.value)
    if (o && detail.value && o.status !== detail.value.status) loadDetail(o.id)
  } finally {
    runsLoading.value = false
  }
}
async function loadDetail(id: number) {
  detailLoading.value = true
  try {
    const d = await rsiApi.runDetail(id)
    if (openId.value !== id) return
    detail.value = d
    editingPrompt.value = false
    draft.value = d.newPrompt || ''
    view.value = 'diff'
  } finally {
    detailLoading.value = false
  }
}
function toggleRun(r: any) {
  if (openId.value === r.id) { openId.value = null; detail.value = null; return }
  openId.value = r.id
  detail.value = null
  loadDetail(r.id)
}
async function afterAction() {
  await Promise.all([load(), loadRuns(true)])
  if (openId.value) loadDetail(openId.value)
}

async function apply() {
  const d = detail.value
  if (!d) return
  const prompt = editingPrompt.value ? draft.value.trim() : undefined
  if (editingPrompt.value && !prompt) return toast.warning('提示词不能为空')
  const msg = d.conflict
    ? `提案生成后，Agent 的提示词已经被修改过（当前 v${d.agent?.version}）。采纳会用新提示词覆盖这些修改，确定继续？`
    : `新提示词会保存为「${d.agent?.name || 'Agent'}」的新版本（当前 v${d.agent?.version}），之后可以在这里回滚。`
  if (!(await confirm({ title: '采纳这次迭代？', message: msg, danger: !!d.conflict, okText: '采纳' }))) return
  acting.value = true
  try {
    const r = await rsiApi.apply(d.id, { prompt, force: !!d.conflict })
    toast.success(`已采纳，Agent 更新到 v${r.newVersion}`)
    await afterAction()
  } finally { acting.value = false }
}
async function reject() {
  const d = detail.value
  if (!d) return
  if (!(await confirm({ title: '忽略这次提案？', message: 'Agent 不会有任何改动。这批评测结果不会再用于下一轮迭代。', okText: '忽略' }))) return
  acting.value = true
  try {
    await rsiApi.reject(d.id)
    toast.success('已忽略')
    await afterAction()
  } finally { acting.value = false }
}
async function rollback() {
  const d = detail.value
  if (!d) return
  const msg = d.conflict
    ? `采纳之后 Agent 的提示词又被修改过（当前 v${d.agent?.version}）。回滚会把提示词恢复为 v${d.baseVersion} 的内容并覆盖这些修改，确定继续？`
    : `提示词会恢复为 v${d.baseVersion} 的内容，并保存为一个新版本（不会删除历史版本）。`
  if (!(await confirm({ title: '回滚这次迭代？', message: msg, danger: true, okText: '回滚' }))) return
  acting.value = true
  try {
    const r = await rsiApi.rollback(d.id, !!d.conflict)
    toast.success(`已回滚，Agent 更新到 v${r.newVersion}`)
    await afterAction()
  } finally { acting.value = false }
}
function startEdit() {
  draft.value = detail.value?.newPrompt || ''
  editingPrompt.value = true
}
const shownNew = computed(() => (editingPrompt.value ? draft.value : detail.value?.newPrompt || ''))
</script>

<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">RSI 自迭代</h1>
        <div class="page-sub">定时读取评测任务的评分与修改意见，让模型改写 Agent 的系统提示词；可以自动保存为新版本，也可以先出提案、人工确认后再采纳，每次迭代都能回滚。</div>
      </div>
      <div class="page-actions">
        <button class="btn" @click="load"><RefreshCw :class="{ spin: loading }" /> 刷新</button>
        <button v-if="canEdit" class="btn btn-primary" @click="edit()"><Plus /> 新建自迭代任务</button>
      </div>
    </div>

    <div class="flow">
      <div class="flow-step"><span class="fs-ico blue"><ClipboardCheck /></span><div><div class="fs-t">评测任务</div><div class="fs-d">前提：先有评测任务给 Agent 打分</div></div></div>
      <ArrowRight class="flow-arrow" />
      <div class="flow-step"><span class="fs-ico cyan"><FileSearch /></span><div><div class="fs-t">收集评测结果</div><div class="fs-d">只取上一轮之后的新结果</div></div></div>
      <ArrowRight class="flow-arrow" />
      <div class="flow-step"><span class="fs-ico purple"><Wand2 /></span><div><div class="fs-t">优化提示词</div><div class="fs-d">归纳问题，改写系统提示词</div></div></div>
      <ArrowRight class="flow-arrow" />
      <div class="flow-step"><span class="fs-ico green"><BadgeCheck /></span><div><div class="fs-t">采纳 / 回滚</div><div class="fs-d">保存为 Agent 新版本，可回滚</div></div></div>
      <div class="flow-stats">
        <div><b>{{ stats.enabled }}</b><span>/ {{ stats.total }} 启用</span></div>
        <div :class="{ hot: stats.pending }"><b>{{ stats.pending }}</b><span>待确认</span></div>
        <div><b>{{ stats.applied }}</b><span>已采纳</span></div>
      </div>
    </div>

    <div class="row" style="margin-bottom: 12px"><SearchInput v-model="q" placeholder="搜索任务名称" width="100%" style="flex: 1" /></div>
    <div class="table-wrap">
      <table class="table">
        <thead><tr><th>自迭代任务</th><th>Agent</th><th>评测任务</th><th>迭代周期</th><th>策略</th><th>最近一次迭代</th><th class="actions">操作</th></tr></thead>
        <tbody>
          <tr v-for="t in rows" :key="t.id" class="clickable" @click="openRuns(t)">
            <td>
              <div class="cell-main">{{ t.name }}</div>
              <div class="tiny muted">共 {{ t.runs || 0 }} 轮 · 已采纳 {{ t.applied || 0 }}</div>
            </td>
            <td>
              <div v-if="t.agent" class="row" style="gap: 6px">
                <AgentAvatar :name="t.agent.name" :avatar="t.agent.avatar" :size="20" :radius="6" />
                <span class="small ellipsis" style="max-width: 140px">{{ t.agent.name }}</span>
                <span class="tag tag-mono">v{{ t.agent.version }}</span>
              </div>
              <span v-else class="tag tag-red">Agent 已删除</span>
            </td>
            <td @click.stop>
              <button v-if="t.evalTask" class="link-btn small ellipsis" style="max-width: 180px" :title="`查看评测任务：${t.evalTask.name}`" @click="router.push(`/evals/${t.evalTask.id}`)">{{ t.evalTask.name }}</button>
              <span v-else class="tag tag-red"><AlertTriangle /> 评测任务已删除</span>
              <div v-if="t.evalTask && !t.evalTask.covers" class="tiny" style="color: var(--orange-text)">已不再覆盖该 Agent</div>
              <div v-else-if="t.runEvalFirst" class="tiny muted">迭代前先执行评测</div>
            </td>
            <td>
              <span class="tag tag-round" :class="t.enabled ? 'tag-green' : ''">{{ period(t) }}{{ t.enabled ? '' : '（已暂停）' }}</span>
              <div class="tiny muted mono">{{ t.cron }}<template v-if="t.enabled && t.nextFireAt"> · 下次 {{ fmtTime(t.nextFireAt, false) }}</template></div>
            </td>
            <td>
              <span class="tag tag-round" :class="t.autoApply ? 'tag-purple' : 'tag-blue'"><Zap v-if="t.autoApply" /><UserCheck v-else />{{ t.autoApply ? '自动采纳' : '人工确认' }}</span>
              <div class="tiny muted">目标 {{ t.targetScore }} 分 · 至少 {{ t.minSamples }} 条样本</div>
            </td>
            <td>
              <div class="row" style="gap: 6px">
                <span v-if="t.running" class="tag tag-blue tag-round"><Loader2 class="spin" />{{ RSI_STAGE[t.lastRun?.stage] || '迭代中' }}</span>
                <span v-else-if="t.pending" class="tag tag-orange tag-round">{{ t.pending }} 个提案待确认</span>
                <span v-else-if="t.lastRun" class="tag tag-round" :class="RSI_STATUS[t.lastRun.status]?.tone">{{ RSI_STATUS[t.lastRun.status]?.label }}</span>
                <span v-else class="muted small">尚未迭代</span>
                <ScoreBadge v-if="t.lastRun?.avgScore != null" :score="t.lastRun.avgScore" size="sm" />
              </div>
              <div v-if="t.lastRunAt" class="tiny muted">{{ fmtTime(t.lastRunAt) }}</div>
            </td>
            <td class="actions" @click.stop>
              <button class="icon-btn" title="迭代记录" @click="openRuns(t)"><History /></button>
              <template v-if="canEdit">
                <button class="icon-btn" :title="t.pending ? '有提案待确认，先去处理' : '立即迭代一轮'" :disabled="t.running" @click="run(t)"><Play /></button>
                <button class="icon-btn" :title="t.enabled ? '暂停定时迭代' : '启用定时迭代'" @click="toggle(t)"><Pause v-if="t.enabled" /><Zap v-else /></button>
                <button class="btn btn-sm" @click="edit(t)">编辑</button>
                <button class="icon-btn danger" title="删除" :disabled="t.running" @click="remove(t)"><Trash2 /></button>
              </template>
            </td>
          </tr>
        </tbody>
      </table>
      <Empty v-if="loaded && !rows.length && !loading" :icon="IterationCw" :title="q ? '没有匹配的自迭代任务' : '还没有自迭代任务'" desc="先为 Agent 创建评测任务，再创建自迭代任务，让 Agent 根据评测结果定时优化自己的提示词">
        <div v-if="!q" class="row" style="gap: 8px; margin-top: 10px; justify-content: center">
          <RouterLink to="/evals" class="btn btn-soft"><ClipboardCheck /> 去创建评测任务</RouterLink>
          <button v-if="canEdit" class="btn btn-primary" @click="edit()"><Plus /> 新建自迭代任务</button>
        </div>
      </Empty>
    </div>

    <RsiTaskModal :open="editOpen" :task="editing" @close="editOpen = false" @saved="load" />

    <!-- ============ 迭代记录 ============ -->
    <Drawer :open="!!cur" width="920px" @close="cur = null">
      <template #header>
        <div style="flex: 1; min-width: 0">
          <h3 class="dr-title"><IterationCw /> <span class="ellipsis">{{ cur?.name }}</span></h3>
          <p class="dr-sub">
            <span v-if="cur?.agent">Agent：{{ cur.agent.name }} · 当前 v{{ cur.agent.version }}</span>
            <span v-if="cur?.evalTask"> · 评测任务：{{ cur.evalTask.name }}</span>
            <span> · {{ cur?.autoApply ? '自动采纳' : '人工确认' }}</span>
          </p>
        </div>
        <button v-if="canEdit" class="btn btn-sm btn-soft" :disabled="cur?.running || !!cur?.pending" :title="cur?.pending ? '先处理待确认的提案' : ''" @click="run(cur)"><Play /> 立即迭代</button>
        <button class="icon-btn" title="刷新" @click="loadRuns()"><RefreshCw :class="{ spin: runsLoading }" /></button>
      </template>

      <div v-if="cur?.pending" class="notice notice-warn" style="margin-bottom: 12px"><AlertTriangle /> 有提案等待确认：采纳或忽略之后，定时迭代才会继续。</div>

      <div v-for="r in runs" :key="r.id" class="run" :class="{ open: openId === r.id }">
        <button class="run-head" @click="toggleRun(r)">
          <ChevronRight class="run-caret" />
          <span class="mono small muted">#{{ r.id }}</span>
          <span class="tag tag-round" :class="RSI_STATUS[r.status]?.tone"><Loader2 v-if="r.status === 'running'" class="spin" />{{ r.status === 'running' ? RSI_STAGE[r.stage] || '迭代中' : RSI_STATUS[r.status]?.label }}</span>
          <span class="tag">{{ RSI_TRIGGER[r.triggerType] || r.triggerType }}</span>
          <span v-if="r.baseVersion != null" class="small mono">v{{ r.baseVersion }}<template v-if="r.newVersion != null && r.status !== 'pending'"> → v{{ r.newVersion }}</template></span>
          <span v-if="r.sampleCount" class="small muted">{{ r.sampleCount }} 条样本</span>
          <ScoreBadge v-if="r.avgScore != null" :score="r.avgScore" size="sm" />
          <span class="run-msg ellipsis" :title="r.message">{{ r.message || (r.changes?.length ? r.changes.map((c: any) => c.title).join('；') : '') }}</span>
          <span class="tiny muted nowrap">{{ fmtTime(r.createdAt, false) }}</span>
        </button>

        <div v-if="openId === r.id" class="run-body">
          <div v-if="detailLoading && !detail" class="skeleton" style="height: 80px" />
          <template v-else-if="detail">
            <div v-if="detail.status === 'running'" class="run-running"><Sparkles /> {{ RSI_STAGE[detail.stage] || '迭代中' }}…完成后会自动刷新</div>
            <div v-if="detail.message" class="notice" :class="detail.status === 'failed' ? 'notice-danger' : detail.status === 'pending' ? 'notice-warn' : 'notice-info'" style="margin-bottom: 12px"><AlertTriangle v-if="detail.status === 'failed' || detail.status === 'pending'" /><span>{{ detail.message }}</span></div>
            <div v-if="detail.conflict" class="notice notice-warn" style="margin-bottom: 12px"><AlertTriangle /> <span>{{ detail.status === 'pending' ? '提案生成后' : '采纳之后' }}，Agent 的提示词又被修改过（当前 v{{ detail.agent?.version }}）。{{ detail.status === 'pending' ? '采纳' : '回滚' }}会覆盖这些修改。</span></div>

            <div class="meta">
              <div><span>样本</span><b>{{ detail.sampleCount || 0 }} 条</b></div>
              <div><span>平均分</span><b>{{ detail.avgScore ?? '—' }}</b></div>
              <div><span>优化模型</span><b class="mono">{{ detail.optimizerModelRef || '—' }}</b></div>
              <div><span>Token</span><b>{{ (detail.inputTokens || 0) + (detail.outputTokens || 0) }}</b></div>
              <div><span>发起</span><b>{{ detail.triggerType === 'schedule' ? '定时触发' : detail.creator?.displayName || '手动' }}</b></div>
              <div v-if="detail.appliedAt"><span>{{ detail.status === 'rolled_back' ? '采纳（已回滚）' : '采纳' }}</span><b>{{ detail.appliedBy?.displayName || '自动' }} · {{ fmtTime(detail.appliedAt, false) }}</b></div>
              <div v-if="detail.evalRunId"><span>评测批次</span><b><button class="link-btn" @click="router.push(`/evals/${cur?.evalTask?.id}`)">#{{ detail.evalRunId }}</button></b></div>
            </div>

            <template v-if="detail.analysis">
              <div class="sec-title">问题归纳</div>
              <div class="analysis"><MarkdownView :source="detail.analysis" compact /></div>
            </template>
            <template v-if="detail.changes?.length">
              <div class="sec-title">改动要点</div>
              <ul class="changes">
                <li v-for="(c, i) in detail.changes" :key="i"><b>{{ c.title }}</b><span v-if="c.reason"> — {{ c.reason }}</span></li>
              </ul>
            </template>

            <template v-if="detail.newPrompt">
              <div class="sec-title row">
                <span>提示词改动</span>
                <span class="tag tag-mono">v{{ detail.baseVersion }}{{ detail.status === 'pending' ? ' → 新版本' : detail.status === 'applied' ? ` → v${detail.newVersion}` : '' }}</span>
                <div class="spacer" />
                <div v-if="!editingPrompt" class="segmented mini">
                  <button :class="{ active: view === 'diff' }" @click="view = 'diff'"><GitCompare /> 对比</button>
                  <button :class="{ active: view === 'new' }" @click="view = 'new'">新提示词</button>
                  <button :class="{ active: view === 'old' }" @click="view = 'old'">原提示词</button>
                </div>
                <button v-if="detail.status === 'pending' && canApply && !editingPrompt" class="btn btn-sm" @click="startEdit"><Pencil /> 编辑后采纳</button>
                <button v-if="editingPrompt" class="btn btn-sm" @click="editingPrompt = false">取消编辑</button>
              </div>
              <template v-if="editingPrompt">
                <textarea v-model="draft" class="textarea prompt-edit" spellcheck="false" />
                <div class="hint" style="margin: 6px 0 10px">下面是你编辑后的内容与原提示词的对比：</div>
                <PromptDiff :old-text="detail.oldPrompt || ''" :new-text="shownNew" />
              </template>
              <PromptDiff v-else-if="view === 'diff'" :old-text="detail.oldPrompt || ''" :new-text="detail.newPrompt" />
              <pre v-else class="prompt-raw">{{ view === 'new' ? detail.newPrompt : detail.oldPrompt || '（原提示词为空）' }}</pre>
            </template>

            <div v-if="(detail.status === 'pending' || detail.status === 'applied') && (canApply || canEdit)" class="run-acts">
              <template v-if="detail.status === 'pending'">
                <span class="muted small">采纳后保存为 Agent 的新版本；忽略则不做任何改动。</span>
                <div class="spacer" />
                <button v-if="canEdit" class="btn" :disabled="acting" @click="reject"><X /> 忽略</button>
                <button v-if="canApply" class="btn btn-primary" :disabled="acting" @click="apply"><Check /> {{ editingPrompt ? '采纳编辑后的版本' : '采纳' }}</button>
              </template>
              <template v-else>
                <span class="muted small">效果不如预期？可以把提示词恢复为迭代前（v{{ detail.baseVersion }}）的内容。</span>
                <div class="spacer" />
                <button class="btn" @click="router.push(`/agents/${detail.agentId}`)">查看 Agent</button>
                <button v-if="canApply" class="btn btn-danger-ghost" :disabled="acting" @click="rollback"><Undo2 /> 回滚</button>
              </template>
            </div>
          </template>
        </div>
      </div>

      <Empty v-if="!runs.length && !runsLoading" :icon="History" title="还没有迭代记录" desc="到达迭代周期后会自动执行，也可以点击右上角「立即迭代」" />
      <div v-if="runTotal > runSize" class="table-foot"><span>共 {{ runTotal }} 轮</span><Pagination v-model:page="runPage" :size="runSize" :total="runTotal" @change="loadRuns()" /></div>
    </Drawer>
  </div>
</template>

<style scoped>
.table-wrap { overflow-x: auto; }
.nowrap { white-space: nowrap; }
.tag svg { width: 11px; height: 11px; }
.flow { display: flex; align-items: center; gap: 10px; padding: 12px 16px; margin-bottom: 14px; border: 1px solid var(--border); border-radius: var(--radius-lg); background: linear-gradient(90deg, var(--primary-soft), transparent 60%), var(--bg-elev); flex-wrap: wrap; }
.flow-step { display: flex; align-items: center; gap: 9px; }
.fs-ico { width: 30px; height: 30px; border-radius: 9px; display: inline-flex; align-items: center; justify-content: center; flex-shrink: 0; }
.fs-ico svg { width: 15px; height: 15px; }
.fs-ico.blue { background: var(--primary-soft-2, var(--primary-soft)); color: var(--primary); }
.fs-ico.cyan { background: var(--primary-soft); color: var(--primary-text); }
.fs-ico.purple { background: var(--purple-soft); color: var(--purple-text); }
.fs-ico.green { background: var(--primary-soft); color: var(--primary-text); }
.fs-t { font-size: 13px; font-weight: 650; }
.fs-d { font-size: 11.5px; color: var(--text-3); }
.flow-arrow { width: 14px; height: 14px; color: var(--text-4); flex-shrink: 0; }
.flow-stats { margin-left: auto; display: flex; gap: 18px; }
.flow-stats > div { display: flex; align-items: baseline; gap: 5px; font-size: 12px; color: var(--text-3); }
.flow-stats b { font-size: 18px; color: var(--text); font-variant-numeric: tabular-nums; }
.flow-stats .hot b { color: var(--orange-text); }

.dr-title { font-size: 16px; font-weight: 650; display: flex; align-items: center; gap: 8px; min-width: 0; }
.dr-title svg { width: 16px; height: 16px; color: var(--primary); flex-shrink: 0; }
.dr-sub { font-size: 12.5px; color: var(--text-3); margin-top: 3px; }
.run { border: 1px solid var(--border); border-radius: 12px; margin-bottom: 8px; background: var(--bg-elev); overflow: hidden; }
.run.open { border-color: var(--primary-soft-2, var(--border-strong)); box-shadow: var(--shadow-sm); }
.run-head { width: 100%; display: flex; align-items: center; gap: 8px; padding: 10px 12px; border: none; background: transparent; cursor: pointer; text-align: left; font: inherit; color: inherit; }
.run-head:hover { background: var(--bg-hover); }
.run-caret { width: 14px; height: 14px; color: var(--text-4); flex-shrink: 0; transition: transform .15s; }
.run.open .run-caret { transform: rotate(90deg); }
.run-msg { flex: 1; min-width: 0; font-size: 12.5px; color: var(--text-3); }
.run-body { padding: 4px 14px 14px; border-top: 1px solid var(--divider); }
.run-running { display: flex; align-items: center; gap: 8px; padding: 14px 0 6px; color: var(--primary-text); font-size: 13px; }
.run-running svg { width: 15px; height: 15px; animation: rsi-pulse 1.4s ease-in-out infinite; }
@keyframes rsi-pulse { 0%, 100% { opacity: .45; transform: scale(.9); } 50% { opacity: 1; transform: scale(1.1); } }
.notice { align-items: flex-start; line-height: 1.6; margin-top: 10px; }
.notice svg { margin-top: 2px; }
.meta { display: flex; flex-wrap: wrap; gap: 8px 22px; padding: 12px 0 2px; font-size: 12.5px; }
.meta > div { display: flex; align-items: baseline; gap: 6px; }
.meta span { color: var(--text-3); }
.meta b { font-weight: 600; }
.sec-title { font-size: 12.5px; font-weight: 650; color: var(--text-2); margin: 16px 0 8px; gap: 8px; }
.analysis { padding: 10px 14px; border-radius: 10px; background: var(--bg-muted); }
.changes { margin: 0; padding-left: 18px; font-size: 13px; line-height: 1.8; }
.changes span { color: var(--text-2); }
.segmented.mini { padding: 2px; }
.segmented.mini button { height: 22px; padding: 0 9px; font-size: 12px; }
.segmented.mini button svg { width: 12px; height: 12px; }
.prompt-raw { margin: 0; max-height: 46vh; overflow: auto; padding: 12px 14px; border: 1px solid var(--border); border-radius: 12px; background: var(--bg-muted); font-family: var(--mono); font-size: 12.5px; line-height: 1.65; white-space: pre-wrap; word-break: break-word; }
.prompt-edit { width: 100%; min-height: 240px; font-family: var(--mono); font-size: 12.5px; line-height: 1.65; }
.run-acts { display: flex; align-items: center; gap: 8px; margin-top: 14px; padding-top: 12px; border-top: 1px solid var(--divider); }
</style>
