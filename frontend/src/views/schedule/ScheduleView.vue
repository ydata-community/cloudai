<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { RefreshCw, Plus, History, Zap, Pause, Play, Trash2, CalendarClock } from 'lucide-vue-next'
import { scheduleApi, RUN_STATUS, DEP_STATE } from '@/api/schedule'
import { useAuth } from '@/stores/auth'
import SearchInput from '@/components/ui/SearchInput.vue'
import Select from '@/components/ui/Select.vue'
import Modal from '@/components/ui/Modal.vue'
import Empty from '@/components/ui/Empty.vue'
import ScheduleEditModal from '@/components/ops/ScheduleEditModal.vue'
import { confirm, toast } from '@/components/ui/toast'
import { debounce, fmtTime, shortId } from '@/utils/format'

const auth = useAuth()
const router = useRouter()
const canEdit = computed(() => auth.can('schedule:edit'))
const q = ref('')
const status = ref('all')
const rows = ref<any[]>([])
const loading = ref(false)

async function load() {
  loading.value = true
  try { rows.value = await scheduleApi.list(q.value, status.value) } finally { loading.value = false }
}
onMounted(load)
watch(q, debounce(load, 300))
watch(status, load)

const editOpen = ref(false)
const editing = ref<any>(null)
function edit(t?: any) { editing.value = t || null; editOpen.value = true }

async function trigger(t: any) {
  await scheduleApi.trigger(t.id)
  toast.success(t.dependencies?.items?.length ? '已触发，等待上游依赖就绪后执行' : '已触发执行')
  setTimeout(load, 800)
}
async function toggle(t: any) {
  await scheduleApi.enable(t.id, !t.enabled)
  toast.success(t.enabled ? '已暂停' : '已启用')
  load()
}
async function remove(t: any) {
  if (!(await confirm({ title: `删除定时任务「${t.name}」？`, message: '执行记录会一并删除，已产生的会话保留。', danger: true, okText: '删除' }))) return
  await scheduleApi.remove(t.id)
  load()
}

// 执行记录
const runsOf = ref<any>(null)
const runs = ref<any[]>([])
const onlyUnfinished = ref(false)
const errDetail = ref('')
async function openRuns(t: any) {
  runsOf.value = t
  onlyUnfinished.value = false
  await loadRuns()
}
async function loadRuns() {
  runs.value = (await scheduleApi.runs(runsOf.value.id, onlyUnfinished.value)).records
}
watch(onlyUnfinished, () => runsOf.value && loadRuns())

// 等待上游的记录：查看依赖状态、放行、取消
const depOf = ref<any>(null)
async function releaseRun(r: any) {
  if (!(await confirm({ title: '放行这次执行？', message: '不再检查上游依赖，立即执行任务。', okText: '放行' }))) return
  await scheduleApi.releaseRun(runsOf.value.id, r.id)
  toast.success('已放行')
  loadRuns()
  load()
}
async function cancelRun(r: any) {
  if (!(await confirm({ title: '取消等待？', message: '这次执行会记为已跳过。', danger: true, okText: '取消等待' }))) return
  await scheduleApi.cancelRun(runsOf.value.id, r.id)
  loadRuns()
  load()
}
</script>

<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">定时任务</h1>
        <div class="page-sub">按 cron 周期创建 Agent Session，并自动发送任务说明执行。</div>
      </div>
      <div class="page-actions">
        <button class="btn" @click="load"><RefreshCw :class="{ spin: loading }" /> 刷新</button>
        <button v-if="canEdit" class="btn btn-primary" @click="edit()"><Plus /> 新建任务</button>
      </div>
    </div>
    <div class="row" style="margin-bottom: 12px">
      <SearchInput v-model="q" placeholder="搜索任务名、描述或 Prompt" width="100%" style="flex: 1" />
      <Select v-model="status" :options="[{ label: '全部状态', value: 'all' }, { label: '已开启', value: 'enabled' }, { label: '已暂停', value: 'disabled' }]" style="width: 130px" />
    </div>
    <div class="table-wrap">
      <table class="table">
        <thead><tr><th>任务</th><th>Agent</th><th>创建人</th><th>周期</th><th>下次触发</th><th>最近执行</th><th class="actions">操作</th></tr></thead>
        <tbody>
          <tr v-for="t in rows" :key="t.id">
            <td>
              <div class="row" style="gap: 8px">
                <span class="cell-main">{{ t.name }}</span>
                <span class="tag tag-round" :class="t.enabled ? 'tag-green' : ''">{{ t.enabled ? '已开启' : '已暂停' }}</span>
              </div>
            </td>
            <td>
              <div>{{ t.agentName }}</div>
              <div class="cell-sub row" style="gap: 6px">
                <span>{{ t.agentVersion ? `v${t.agentVersion}` : 'latest' }}</span>
                <button v-if="t.sessionMode === 'merge' && t.mergeSessionId" class="tag tag-blue tag-round mode-tag" title="所有执行都续写在同一个对话里，点击查看" @click="router.push(`/sessions/${t.mergeSessionId}`)">合并对话</button>
                <span v-else class="tag tag-round mode-tag" :class="t.sessionMode === 'merge' ? 'tag-blue' : ''" :title="t.sessionMode === 'merge' ? '所有执行都续写在同一个对话里（首次执行后生成）' : '每次执行新建一个对话'">{{ t.sessionMode === 'merge' ? '合并对话' : '独立对话' }}</span>
              </div>
            </td>
            <td class="small">{{ t.creator }}</td>
            <td><div class="mono small">{{ t.cron }}</div><div class="tiny muted">{{ t.timezone }}</div></td>
            <td class="small">{{ t.enabled ? fmtTime(t.nextFireAt) : '—' }}</td>
            <td>
              <span v-if="t.running" class="tag tag-blue tag-round st">执行中</span>
              <span v-else-if="t.lastStatus" class="tag tag-round st" :class="RUN_STATUS[t.lastStatus]?.tone">{{ RUN_STATUS[t.lastStatus]?.label }}</span>
              <span v-else class="muted small">—</span>
              <div v-if="t.lastRunAt" class="tiny muted">{{ fmtTime(t.lastRunAt) }}</div>
            </td>
            <td class="actions">
              <button class="icon-btn" title="执行记录" @click="openRuns(t)"><History /></button>
              <template v-if="canEdit">
                <button class="icon-btn" title="立即执行" @click="trigger(t)"><Zap /></button>
                <button class="icon-btn" :title="t.enabled ? '暂停' : '启用'" @click="toggle(t)"><Pause v-if="t.enabled" /><Play v-else /></button>
                <button class="btn btn-sm" @click="edit(t)">编辑</button>
                <button class="icon-btn danger" title="删除" @click="remove(t)"><Trash2 /></button>
              </template>
            </td>
          </tr>
        </tbody>
      </table>
      <Empty v-if="!rows.length && !loading" :icon="CalendarClock" title="暂无定时任务" desc="让 Agent 按计划自动执行，例如每天 9 点生成日报" />
    </div>

    <ScheduleEditModal :open="editOpen" :task="editing" @close="editOpen = false" @saved="load" />

    <Modal :open="!!runsOf" :title="runsOf?.name" width="820px" @close="runsOf = null">
      <label class="row small" style="gap: 6px; margin-bottom: 12px; cursor: pointer"><input v-model="onlyUnfinished" type="checkbox" /> 仅未完成执行记录</label>
      <div class="table-wrap">
        <table class="table">
          <thead><tr><th>计划时间</th><th>业务日期</th><th>状态</th><th>Session</th><th>错误</th><th class="actions">操作</th></tr></thead>
          <tbody>
            <tr v-for="r in runs" :key="r.id">
              <td class="small">{{ fmtTime(r.plannedAt) }} <span v-if="r.manual" class="tag">手动</span><span v-if="r.attempt > 1" class="tag">第 {{ r.attempt }} 次</span></td>
              <td class="small mono">{{ r.bizdate || '—' }}</td>
              <td>
                <span class="tag tag-round" :class="RUN_STATUS[r.status]?.tone">{{ RUN_STATUS[r.status]?.label || r.status }}</span>
                <div v-if="r.status === 'waiting' && r.nextCheckAt" class="tiny muted">下次检查 {{ fmtTime(r.nextCheckAt) }}</div>
              </td>
              <td><button v-if="r.sessionId" class="link-btn mono" @click="router.push(`/sessions/${r.sessionId}`)">{{ shortId(r.sessionId) }}</button><span v-else>—</span></td>
              <td class="small ellipsis" style="max-width: 240px">{{ r.error || '—' }}</td>
              <td class="actions">
                <button v-if="r.depState" class="link-btn small" style="color: var(--text)" @click="depOf = r">依赖</button>
                <button v-if="r.error" class="link-btn small" style="color: var(--text)" @click="errDetail = r.error">详情</button>
                <template v-if="canEdit && r.status === 'waiting'">
                  <button class="link-btn small" @click="releaseRun(r)">放行</button>
                  <button class="link-btn small" style="color: var(--red)" @click="cancelRun(r)">取消</button>
                </template>
              </td>
            </tr>
          </tbody>
        </table>
        <Empty v-if="!runs.length" title="暂无执行记录" compact />
      </div>
    </Modal>
    <Modal :open="!!depOf" title="上游依赖状态" :subtitle="depOf?.depState?.checkedAt ? `最近检查：${fmtTime(depOf.depState.checkedAt)}` : ''" width="640px" @close="depOf = null">
      <div v-if="depOf?.depState?.error" class="code-soft" style="margin-bottom: 10px">检查异常：{{ depOf.depState.error }}</div>
      <div class="table-wrap">
        <table class="table">
          <thead><tr><th>平台</th><th>任务</th><th>业务日期</th><th>状态</th><th>说明</th></tr></thead>
          <tbody>
            <tr v-for="d in depOf?.depState?.results || []" :key="d.key">
              <td class="small">{{ d.platform === 'heart' ? 'Heart' : d.platform === 'dataworks' ? 'DataWorks' : d.platform }}</td>
              <td class="small mono">{{ d.taskKey }}</td>
              <td class="small mono">{{ d.bizdate }}</td>
              <td><span class="tag tag-round" :class="DEP_STATE[d.state]?.tone">{{ DEP_STATE[d.state]?.label || d.state }}</span><div v-if="d.rawStatus" class="tiny muted mono">{{ d.rawStatus }}</div></td>
              <td class="small">{{ d.detail || '—' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </Modal>
    <Modal :open="!!errDetail" title="错误详情" width="560px" @close="errDetail = ''">
      <pre class="code-soft">{{ errDetail }}</pre>
    </Modal>
  </div>
</template>

<style scoped>
.st { min-width: 70px; justify-content: center; }
.mode-tag { height: 18px; font-size: 11px; padding: 0 7px; }
button.mode-tag { cursor: pointer; border: none; }
button.mode-tag:hover { text-decoration: underline; }
</style>
