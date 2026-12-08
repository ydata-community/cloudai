<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Bot, Plus, Trash2, CheckCircle2, X, MessagesSquare, Split, Radar } from 'lucide-vue-next'
import Modal from '@/components/ui/Modal.vue'
import Select from '@/components/ui/Select.vue'
import Switch from '@/components/ui/Switch.vue'
import { scheduleApi, channelApi, DEP_PLATFORMS, DEP_STATE, defaultDependencies } from '@/api/schedule'
import { optionApi } from '@/api/session'
import { http } from '@/api/http'
import { toast } from '@/components/ui/toast'
import { fmtTime } from '@/utils/format'

const props = defineProps<{ open: boolean; task: any | null }>()
const emit = defineEmits<{ (e: 'close'): void; (e: 'saved'): void }>()

const agents = ref<any[]>([])
const envs = ref<any[]>([])
const channels = ref<any[]>([])
const versions = ref<any[]>([])
/** 所选 Agent 在编排配置里设置的定时任务会话方式：merge=放入同一个对话 split=每次拆分 */
const sessionMode = ref<'merge' | 'split'>('split')
const f = ref<any>({})
const mode = ref('hourly')
const hour = ref(9)
const minute = ref(0)
const weekdays = ref<number[]>([1])
const monthDay = ref(1)
const customCron = ref('0 * * * *')
const next = ref<string[]>([])
const saving = ref(false)
/** 上游依赖（Heart / DataWorks 任务，经本空间的 MCP 源检查） */
const deps = ref<any>(defaultDependencies())
const mcpSources = ref<any[]>([])
const checking = ref(false)
const checkRes = ref<{ bizdate: string; outcome: string; results: any[] } | null>(null)

const MODES = [
  { k: 'hourly', l: '每小时' }, { k: 'daily', l: '每天' }, { k: 'workday', l: '工作日' },
  { k: 'weekly', l: '每周' }, { k: 'monthly', l: '每月' }, { k: 'cron', l: 'Cron' },
]
const WEEK = ['日', '一', '二', '三', '四', '五', '六']

watch(() => props.open, async (v) => {
  if (!v) return
  const [a, e, c, m] = await Promise.all([optionApi.agents(), optionApi.envs(), channelApi.options().catch(() => []), scheduleApi.mcpSources().catch(() => [])])
  agents.value = a
  envs.value = e
  channels.value = c.filter((x: any) => x.type === 'feishu')
  mcpSources.value = m
  checkRes.value = null
  const t = props.task
  deps.value = t?.dependencies?.items?.length ? fromSaved(t.dependencies) : defaultDependencies()
  f.value = t
    ? { name: t.name, agentId: t.agentId, agentVersion: t.agentVersion ?? '', runtimeEnv: t.runtimeEnv || '', prompt: t.prompt, enabled: t.enabled, retryTimes: t.retryTimes, receivers: JSON.parse(JSON.stringify(t.receivers || [])) }
    : { name: '', agentId: a[0]?.id || '', agentVersion: '', runtimeEnv: e.find((x) => x.isDefault)?.name || '', prompt: '', enabled: true, retryTimes: 1, receivers: [] }
  parseCron(t?.cron || '0 * * * *', t?.cronMode || 'hourly')
})
watch(() => f.value.agentId, async (id) => {
  versions.value = []
  sessionMode.value = 'split'
  if (!id) return
  try {
    const a = await http.get<any>(`/agents/${id}`, undefined, { silent: true })
    if (f.value.agentId !== id) return
    versions.value = a.versions || []
    sessionMode.value = a.config?.schedule?.sessionMode === 'merge' ? 'merge' : 'split'
  } catch { /* ignore */ }
})

function parseCron(c: string, m: string) {
  mode.value = m
  customCron.value = c
  const p = c.split(/\s+/)
  minute.value = Number(p[0]) || 0
  hour.value = Number(p[1]) || 0
  weekdays.value = [1]
  monthDay.value = 1
  if (m === 'weekly') weekdays.value = (p[4] || '1').split(',').map(Number)
  if (m === 'monthly') monthDay.value = Number(p[2]) || 1
}
const cron = computed(() => {
  const mi = minute.value, h = hour.value
  switch (mode.value) {
    case 'hourly': return `${mi} * * * *`
    case 'daily': return `${mi} ${h} * * *`
    case 'workday': return `${mi} ${h} * * 1-5`
    case 'weekly': return `${mi} ${h} * * ${[...weekdays.value].sort().join(',') || '1'}`
    case 'monthly': return `${mi} ${h} ${monthDay.value} * *`
    default: return customCron.value.trim()
  }
})
let timer: any
watch(cron, (c) => {
  clearTimeout(timer)
  timer = setTimeout(async () => {
    try { next.value = await scheduleApi.preview(c) } catch { next.value = [] }
  }, 300)
}, { immediate: true })
const modeLabel = computed(() => (mode.value === 'cron' ? '自定义周期' : MODES.find((m) => m.k === mode.value)?.l + '执行'))

function toggleDay(d: number) {
  const i = weekdays.value.indexOf(d)
  i >= 0 ? weekdays.value.splice(i, 1) : weekdays.value.push(d)
}
function addReceiver() {
  if (f.value.receivers.length >= 10) return toast.warning('最多 10 个接收方')
  f.value.receivers.push({ channelId: channels.value[0]?.id || '', chatId: '', notifyResult: true, notifyFailure: false })
}

function addDep() {
  if (deps.value.items.length >= 20) return toast.warning('上游依赖最多 20 个')
  deps.value.items.push({ platform: 'heart', pluginId: mcpSources.value[0]?.id ?? '', taskKey: '', projectId: '', bizdateOffset: -1, cycleNo: '', acceptRerun: true, toolName: '', bizdateFormat: 'ms', extraArgs: '' })
  checkRes.value = null
}
/** 额外参数：界面上是 JSON 文本，保存时转成对象；空返回 null，解析失败返回 undefined */
function parseExtra(v: any): Record<string, any> | null | undefined {
  if (v == null || String(v).trim() === '') return null
  if (typeof v === 'object') return v
  try {
    const o = JSON.parse(String(v))
    return o && typeof o === 'object' && !Array.isArray(o) ? o : undefined
  } catch {
    return undefined
  }
}
/** 已保存的依赖配置 → 编辑态（额外参数转回 JSON 文本，补齐缺省字段） */
function fromSaved(saved: any) {
  const d = { ...defaultDependencies(), ...JSON.parse(JSON.stringify(saved)) }
  d.items = (d.items || []).map((x: any) => ({
    toolName: '', bizdateFormat: 'ms', acceptRerun: true, projectId: '', ...x,
    cycleNo: x.cycleNo ?? '',
    extraArgs: x.extraArgs && typeof x.extraArgs === 'object' ? JSON.stringify(x.extraArgs) : (x.extraArgs || ''),
  }))
  return d
}
function depsPayload() {
  const d = deps.value
  if (!d.items.length) return null
  return {
    ...d,
    items: d.items.map((x: any) => {
      const it: any = { ...x, taskKey: String(x.taskKey || '').trim(), cycleNo: x.cycleNo === '' || x.cycleNo == null ? null : Number(x.cycleNo) }
      const tool = String(x.toolName || '').trim()
      if (tool) it.toolName = tool
      else delete it.toolName
      const extra = parseExtra(x.extraArgs)
      if (extra && Object.keys(extra).length) it.extraArgs = extra
      else delete it.extraArgs
      if (x.platform !== 'dataworks') { delete it.bizdateFormat; delete it.extraArgs }
      return it
    }),
  }
}
function depsInvalid(): string {
  for (const [i, x] of deps.value.items.entries()) {
    if (!x.pluginId) return `第 ${i + 1} 个依赖未选择 MCP 源`
    if (!String(x.taskKey || '').trim()) return `第 ${i + 1} 个依赖未填写${x.platform === 'heart' ? '任务编码' : '节点 ID'}`
    if (x.platform === 'dataworks' && !String(x.projectId || '').trim()) return `第 ${i + 1} 个依赖未填写 DataWorks 项目 ID`
    if (x.platform === 'dataworks' && parseExtra(x.extraArgs) === undefined) return `第 ${i + 1} 个依赖的额外参数不是合法的 JSON 对象`
  }
  return ''
}
async function checkDeps() {
  const bad = depsInvalid()
  if (bad) return toast.warning(bad)
  checking.value = true
  try { checkRes.value = await scheduleApi.checkDependencies(depsPayload()) } finally { checking.value = false }
}
function resultOf(i: number) {
  return checkRes.value?.results.find((r) => r.key === String(i))
}
const OUTCOME: Record<string, string> = { ready: '全部就绪，到点会直接执行', waiting: '尚未就绪，到点后会等待上游', failed: '上游失败' }

async function save() {
  const v = f.value
  if (!v.name.trim()) return toast.warning('请填写任务名')
  if (!v.agentId) return toast.warning('请选择 Agent')
  if (!v.prompt.trim()) return toast.warning('请填写任务说明')
  if (!next.value.length) return toast.warning('Cron 表达式无效')
  const bad = depsInvalid()
  if (bad) return toast.warning(bad)
  saving.value = true
  try {
    const data = { ...v, agentVersion: v.agentVersion === '' ? null : v.agentVersion, cron: cron.value, cronMode: mode.value, timezone: 'Asia/Shanghai', dependencies: depsPayload() }
    if (props.task) await scheduleApi.update(props.task.id, data)
    else await scheduleApi.create(data)
    toast.success('已保存')
    emit('saved')
    emit('close')
  } finally {
    saving.value = false
  }
}
const agentOptions = computed(() => agents.value.map((a) => ({ label: a.name, value: a.id, sub: a.identifier })))
const versionOptions = computed(() => [{ label: '最新版本', value: '' }, ...versions.value.map((x: any) => ({ label: `v${x.version}`, value: x.version, sub: x.note || '' }))])
const envOptions = computed(() => [{ label: '跟随 Agent 默认', value: '' }, ...envs.value.map((e) => ({ label: e.name, value: e.name }))])
const mcpOptions = computed(() => mcpSources.value.map((p) => ({ label: p.name || p.pluginKey || `#${p.id}`, value: p.id })))
const OFFSETS = [0, -1, -2, -3, -7].map((n) => ({ label: n === 0 ? 'T+0（当天）' : `T${n}`, value: n }))
const BIZDATE_FORMATS = [
  { label: '业务日期传毫秒时间戳', value: 'ms' },
  { label: '业务日期传 yyyy-MM-dd', value: 'yyyy-MM-dd' },
  { label: '业务日期传 yyyyMMdd', value: 'yyyyMMdd' },
]
</script>

<template>
  <Modal :open="open" :title="task ? '编辑定时任务' : '新建定时任务'" :subtitle="sessionMode === 'merge' ? '到点后会把任务说明作为用户消息，续写到该任务的同一个对话里。' : '到点后会创建新的 Session，并把任务说明作为用户消息发送给 Agent。'" width="760px" @close="emit('close')">
    <fieldset class="fieldset">
      <legend>基本信息</legend>
      <div class="form-row">
        <div class="field"><label>任务名</label><input v-model="f.name" class="input" placeholder="例如：离线推数任务延迟归因" /></div>
        <div class="field"><label>Agent</label><Select v-model="f.agentId" :options="agentOptions" searchable chevrons><template #prefix><Bot style="width: 14px; color: var(--text-3)" /></template></Select></div>
      </div>
      <div class="form-row-3">
        <div class="field"><label>版本</label><Select v-model="f.agentVersion" :options="versionOptions" /></div>
        <div class="field"><label>运行环境</label><Select v-model="f.runtimeEnv" :options="envOptions" /></div>
        <div class="field"><label>启用</label><div class="en-box"><Switch v-model="f.enabled" label="创建后启用" /></div></div>
      </div>
      <div v-if="f.agentId" class="mode-note">
        <component :is="sessionMode === 'merge' ? MessagesSquare : Split" />
        <span>会话方式：<b>{{ sessionMode === 'merge' ? '所有沟通放入同一个对话' : '每次执行拆分为独立对话' }}</b></span>
        <span class="muted">由 Agent 编排配置决定</span>
        <RouterLink :to="`/agents/${f.agentId}`" style="margin-left: auto" @click="emit('close')">去修改</RouterLink>
      </div>
      <div class="field"><label>任务说明</label><textarea v-model="f.prompt" class="textarea" rows="3" placeholder="写给 Agent 的任务指令，每次执行都会作为用户消息发送" /></div>
      <div class="field" style="max-width: 180px"><label>失败重试次数</label><input v-model.number="f.retryTimes" type="number" min="0" max="5" class="input" /></div>
      <div class="row" style="justify-content: space-between; align-items: flex-start; margin-bottom: 8px">
        <div><div class="label">消息接收方</div><div class="hint">每个接收方可独立开启结果通知和失败告警；新接收方默认仅开启结果通知（最多 10 个）。</div></div>
        <button class="btn" @click="addReceiver"><Plus /> 添加接收方</button>
      </div>
      <div v-for="(r, i) in f.receivers" :key="i" class="recv">
        <Select v-model="r.channelId" :options="channels.map((c) => ({ label: c.name, value: c.id }))" placeholder="选择飞书通道" style="width: 180px" />
        <input v-model="r.chatId" class="input mono" placeholder="群 chat_id，如 oc_xxx" />
        <Switch v-model="r.notifyResult" size="sm" label="结果" />
        <Switch v-model="r.notifyFailure" size="sm" label="失败告警" />
        <button class="icon-btn sm danger" @click="f.receivers.splice(i, 1)"><Trash2 /></button>
      </div>
      <div v-if="!f.receivers.length" class="empty-box" style="margin-bottom: 14px">{{ channels.length ? '未配置消息接收方，执行完成后仅保留执行记录' : '空间内还没有飞书通道，可先在「消息通道」中创建' }}</div>
    </fieldset>

    <fieldset class="fieldset">
      <legend>上游依赖</legend>
      <div class="row" style="justify-content: space-between; align-items: flex-start; margin-bottom: 8px">
        <div>
          <div class="label">依赖离线任务</div>
          <div class="hint">到点后先检查上游任务在对应业务日期是否成功（只认 SUCCESS），就绪后再执行。通过本空间的 MCP 源查询 Heart / DataWorks。任务说明里可用 <code>${bizdate}</code>（yyyy-MM-dd）、<code>${bizdate_compact}</code>（yyyyMMdd）引用业务日期。</div>
        </div>
        <button class="btn" @click="addDep"><Plus /> 添加依赖</button>
      </div>
      <div v-for="(d, i) in deps.items" :key="i" class="dep">
        <div class="dep-row">
          <Select v-model="d.platform" :options="DEP_PLATFORMS" style="width: 120px" />
          <Select v-model="d.pluginId" :options="mcpOptions" placeholder="选择 MCP 源" style="width: 170px" />
          <input v-if="d.platform === 'dataworks'" v-model="d.projectId" class="input mono" style="width: 110px" placeholder="项目 ID" />
          <input v-model="d.taskKey" class="input mono" style="flex: 1" :placeholder="d.platform === 'heart' ? 'Heart 任务编码，如 dwd_order_di' : 'DataWorks 节点 ID'" />
          <Select v-model="d.bizdateOffset" :options="OFFSETS" style="width: 120px" />
          <button class="icon-btn sm danger" @click="deps.items.splice(i, 1); checkRes = null"><Trash2 /></button>
        </div>
        <div v-if="d.platform === 'heart'" class="dep-row sub">
          <input v-model="d.cycleNo" type="number" min="0" class="input" style="width: 150px" placeholder="周期号（小时任务）" />
          <Switch v-model="d.acceptRerun" size="sm" label="调度实例失败后，接受重跑成功" />
        </div>
        <div v-if="d.platform === 'dataworks'" class="dep-row sub">
          <span class="tiny muted" style="white-space: nowrap">高级</span>
          <input v-model="d.toolName" class="input mono" style="width: 180px" placeholder="工具名，默认 ListInstances" title="官方 MCP Server 中查询实例的工具名，以「工具集成」里发现到的为准" />
          <Select v-model="d.bizdateFormat" :options="BIZDATE_FORMATS" style="width: 200px" />
          <input v-model="d.extraArgs" class="input mono" style="flex: 1" placeholder='额外参数 JSON，如 {"Env":"Prod"}' title="会合并进调用参数，同名时覆盖默认的 ProjectId / TaskId / Bizdate" />
        </div>
        <div v-if="resultOf(i)" class="dep-res">
          <span class="tag tag-round" :class="DEP_STATE[resultOf(i).state]?.tone">{{ DEP_STATE[resultOf(i).state]?.label || resultOf(i).state }}</span>
          <span class="muted">业务日期 {{ resultOf(i).bizdate }}</span>
          <span v-if="resultOf(i).rawStatus" class="mono">{{ resultOf(i).rawStatus }}</span>
          <span class="ellipsis">{{ resultOf(i).detail }}</span>
        </div>
      </div>
      <div v-if="!deps.items.length" class="empty-box" style="margin-bottom: 14px">{{ mcpSources.length ? '未配置上游依赖，到点直接执行' : '空间内还没有 MCP 工具源，可先在「工具集成」中注册 Heart / DataWorks 的 MCP Server' }}</div>
      <template v-else>
        <div class="form-row-3">
          <div class="field"><label>满足条件</label><Select v-model="deps.mode" :options="[{ label: '全部依赖成功', value: 'all' }, { label: '任一依赖成功', value: 'any' }]" /></div>
          <div class="field"><label>上游失败时</label><Select v-model="deps.onUpstreamFailed" :options="[{ label: '本次执行失败', value: 'fail' }, { label: '继续等待（重跑成功后放行）', value: 'wait' }]" /></div>
          <div class="field"><label>等待超时后</label><Select v-model="deps.onTimeout" :options="[{ label: '记为失败', value: 'fail' }, { label: '跳过本次', value: 'skip' }, { label: '照常执行', value: 'run' }]" /></div>
        </div>
        <div class="form-row-3">
          <div class="field"><label>最长等待（分钟）</label><input v-model.number="deps.timeoutMinutes" type="number" min="5" max="2880" class="input" /></div>
          <div class="field"><label>检查间隔（秒）</label><input v-model.number="deps.pollSeconds" type="number" min="30" max="3600" class="input" /></div>
          <div class="field"><label>任务业务日期</label><Select v-model="deps.bizdateOffset" :options="OFFSETS" /></div>
        </div>
        <div class="row" style="gap: 10px; margin-bottom: 14px">
          <button class="btn" :disabled="checking" @click="checkDeps"><Radar /> {{ checking ? '检测中…' : '检测一次' }}</button>
          <span v-if="checkRes" class="small">按今天计算，业务日期 {{ checkRes.bizdate }}：{{ OUTCOME[checkRes.outcome] || checkRes.outcome }}</span>
        </div>
      </template>
    </fieldset>

    <fieldset class="fieldset">
      <legend>执行周期</legend>
      <div class="modes">
        <button v-for="m in MODES" :key="m.k" :class="{ on: mode === m.k }" @click="mode = m.k">{{ m.l }}</button>
      </div>
      <div v-if="mode !== 'cron'" class="row" style="gap: 12px; align-items: flex-end; flex-wrap: wrap; margin-bottom: 12px">
        <div v-if="mode === 'weekly'" class="field" style="margin: 0">
          <label>星期</label>
          <div class="days"><button v-for="(d, i) in WEEK" :key="i" :class="{ on: weekdays.includes(i) }" @click="toggleDay(i)">{{ d }}</button></div>
        </div>
        <div v-if="mode === 'monthly'" class="field" style="margin: 0; width: 100px"><label>日期</label><input v-model.number="monthDay" type="number" min="1" max="31" class="input" /></div>
        <div class="field" style="margin: 0; width: 100px"><label>小时</label><input v-model.number="hour" type="number" min="0" max="23" class="input" :disabled="mode === 'hourly'" /></div>
        <div class="field" style="margin: 0; width: 100px"><label>分钟</label><input v-model.number="minute" type="number" min="0" max="59" class="input" /></div>
      </div>
      <div class="field">
        <label>生成的 Cron 表达式 <span class="hint" style="margin-left: auto; font-weight: 400">时区：Asia/Shanghai</span></label>
        <input v-if="mode === 'cron'" v-model="customCron" class="input mono big" placeholder="分 时 日 月 周，如 */30 * * * *" />
        <input v-else class="input mono big" :value="cron" readonly />
      </div>
      <div class="next" :class="{ bad: !next.length }">
        <CheckCircle2 v-if="next.length" /><X v-else />
        <span class="bold">{{ next.length ? modeLabel : 'Cron 表达式无效' }}</span>
        <span v-if="next.length" class="muted">下次：{{ next.map((n) => fmtTime(n)).join('、') }}</span>
      </div>
    </fieldset>
    <template #footer>
      <button class="btn" @click="emit('close')">取消</button>
      <button class="btn btn-primary" :disabled="saving" @click="save">保存</button>
    </template>
  </Modal>
</template>

<style scoped>
.en-box { height: 34px; display: flex; align-items: center; padding: 0 12px; border: 1px solid var(--border); border-radius: var(--radius); }
.mode-note { display: flex; align-items: center; gap: 8px; padding: 9px 12px; margin-bottom: 14px; border-radius: 10px; background: var(--primary-soft); color: var(--primary-text); font-size: 12.5px; }
.mode-note svg { width: 14px; height: 14px; flex-shrink: 0; }
.mode-note .muted { color: inherit; opacity: .7; }
.recv { display: flex; align-items: center; gap: 10px; padding: 8px 10px; border: 1px solid var(--border); border-radius: 10px; margin-bottom: 8px; }
.recv .input { flex: 1; }
.dep { padding: 8px 10px; border: 1px solid var(--border); border-radius: 10px; margin-bottom: 8px; }
.dep-row { display: flex; align-items: center; gap: 10px; }
.dep-row.sub { margin-top: 8px; }
.dep-res { display: flex; align-items: center; gap: 10px; margin-top: 8px; font-size: 12.5px; min-width: 0; }
.dep-res .ellipsis { flex: 1; min-width: 0; }
.modes { display: flex; gap: 6px; margin-bottom: 14px; }
.modes button { height: 34px; padding: 0 14px; border: none; border-radius: 10px; background: transparent; cursor: pointer; font-weight: 600; color: var(--text-2); }
.modes button.on { background: var(--primary-soft); color: var(--primary-text); }
.days { display: flex; gap: 4px; }
.days button { width: 32px; height: 32px; border-radius: 8px; border: 1px solid var(--border); background: var(--bg-elev); cursor: pointer; }
.days button.on { background: var(--primary); border-color: var(--primary); color: var(--on-primary); }
.input.big { height: 40px; background: var(--bg-muted); font-size: 14px; }
.next { display: flex; align-items: center; gap: 10px; padding: 14px 16px; border: 1px solid var(--border); border-radius: 12px; margin-bottom: 14px; font-size: 13px; flex-wrap: wrap; }
.next svg { width: 16px; height: 16px; color: var(--primary); }
.next.bad svg { color: var(--red); }
</style>
