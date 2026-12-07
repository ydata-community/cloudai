<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Bot, ClipboardCheck, AlertTriangle, UserCheck, Zap } from 'lucide-vue-next'
import Modal from '@/components/ui/Modal.vue'
import Select from '@/components/ui/Select.vue'
import Switch from '@/components/ui/Switch.vue'
import CronPicker from '@/components/ops/CronPicker.vue'
import { rsiApi } from '@/api/rsi'
import { optionApi, type ModelOption } from '@/api/session'
import { toast } from '@/components/ui/toast'

/** 新建 / 编辑 RSI 自迭代任务。前提：所选 Agent 必须已有覆盖它的评测任务 */
const props = defineProps<{ open: boolean; task: any | null }>()
const emit = defineEmits<{ (e: 'close'): void; (e: 'saved', task: any): void }>()

const agents = ref<any[]>([])
const evalTasks = ref<any[]>([])
const models = ref<ModelOption[]>([])
const loading = ref(false)
const saving = ref(false)
const cronValid = ref(true)
const f = ref<any>({})

function blank() {
  return {
    name: '', agentId: '', evalTaskId: null, optimizerModelRef: '', cronMode: 'daily', cron: '0 2 * * *', enabled: true,
    runEvalFirst: true, minSamples: 3, targetScore: 90, autoApply: false, extraInstruction: '',
  }
}

watch(() => props.open, async (v) => {
  if (!v) return
  const t = props.task
  f.value = t
    ? {
        name: t.name, agentId: t.agentId, evalTaskId: t.evalTaskId, optimizerModelRef: t.optimizerModelRef || '', cronMode: t.cronMode, cron: t.cron,
        enabled: !!t.enabled, runEvalFirst: !!t.runEvalFirst, minSamples: t.minSamples, targetScore: t.targetScore, autoApply: !!t.autoApply,
        extraInstruction: t.extraInstruction || '',
      }
    : blank()
  loading.value = true
  try {
    const [o, m] = await Promise.all([rsiApi.options(), optionApi.models()])
    agents.value = o.agents
    evalTasks.value = o.evalTasks
    models.value = m
    if (!t) {
      // 默认选中第一个已经有评测任务的 Agent
      const first = o.agents.find((a: any) => o.evalTasks.some((e: any) => covers(e, a.id))) || o.agents[0]
      f.value.agentId = first?.id || ''
    }
  } finally {
    loading.value = false
  }
})

function covers(e: any, agentId: string) {
  return !e.agentIds?.length || e.agentIds.includes(agentId)
}
/** 覆盖所选 Agent 的评测任务 */
const usable = computed(() => evalTasks.value.filter((e) => f.value.agentId && covers(e, f.value.agentId)))
watch(() => [f.value.agentId, usable.value.length], () => {
  if (loading.value) return
  if (!usable.value.some((e) => e.id === f.value.evalTaskId)) f.value.evalTaskId = usable.value[0]?.id ?? null
  const a = agents.value.find((x) => x.id === f.value.agentId)
  if (!props.task && a && (!f.value.name || f.value.name.endsWith(' · 自迭代'))) f.value.name = `${a.name} · 自迭代`
})
watch(loading, (v) => {
  if (v) return
  if (!usable.value.some((e) => e.id === f.value.evalTaskId)) f.value.evalTaskId = usable.value[0]?.id ?? null
  const a = agents.value.find((x) => x.id === f.value.agentId)
  if (!props.task && a && !f.value.name) f.value.name = `${a.name} · 自迭代`
})

const agentOptions = computed(() => agents.value.map((a) => {
  const n = evalTasks.value.filter((e) => covers(e, a.id)).length
  return { label: a.name, value: a.id, sub: `${a.identifier} · v${a.version}`, extra: n ? `${n} 个评测任务` : '无评测任务' }
}))
const evalOptions = computed(() => usable.value.map((e) => {
  const cnt = e.resultCounts?.[f.value.agentId] || 0
  return { label: e.name, value: e.id, sub: `评测模型 ${e.judgeModelRef || '—'} · 及格线 ${e.passScore ?? '—'}`, extra: cnt ? `${cnt} 条评测结果` : '暂无结果' }
}))
const curEval = computed(() => usable.value.find((e) => e.id === f.value.evalTaskId))
const curCount = computed(() => curEval.value?.resultCounts?.[f.value.agentId] || 0)
const modelOptions = computed(() => [
  { label: '跟随评测任务的评测模型', value: '', sub: curEval.value?.judgeModelRef || undefined },
  ...models.value.flatMap((g) => g.models.map((m) => ({ label: m.displayName || m.modelId, value: m.ref, group: g.providerName }))),
])
const locked = computed(() => !!props.task && (props.task.runs || 0) > 0)

async function save() {
  const v = f.value
  if (!v.name.trim()) return toast.warning('请填写任务名称')
  if (!v.agentId) return toast.warning('请选择要迭代的 Agent')
  if (!v.evalTaskId) return toast.warning('请先为该 Agent 创建评测任务')
  if (!cronValid.value) return toast.warning('Cron 表达式无效')
  const minSamples = Math.floor(Number(v.minSamples))
  const targetScore = Math.floor(Number(v.targetScore))
  if (!(minSamples >= 1 && minSamples <= 300)) return toast.warning('最少样本数须在 1 ~ 300 之间')
  if (!(targetScore >= 1 && targetScore <= 100)) return toast.warning('目标分须在 1 ~ 100 之间')
  saving.value = true
  try {
    const data = { ...v, name: v.name.trim(), minSamples, targetScore, optimizerModelRef: v.optimizerModelRef || null, timezone: 'Asia/Shanghai' }
    const saved = props.task ? await rsiApi.update(props.task.id, data) : await rsiApi.create(data)
    toast.success(props.task ? '已保存' : '自迭代任务已创建')
    emit('saved', saved)
    emit('close')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <Modal
    :open="open" :title="task ? '编辑自迭代任务' : '新建自迭代任务'"
    subtitle="到点后读取评测任务对该 Agent 的评分与修改意见，由优化模型改写系统提示词。" width="780px" :close-on-mask="false" @close="emit('close')"
  >
    <fieldset class="fieldset">
      <legend>迭代对象</legend>
      <div class="form-row">
        <div class="field">
          <label>Agent <span class="req">*</span></label>
          <Select v-model="f.agentId" :options="agentOptions" searchable chevrons :disabled="locked" placeholder="选择要迭代的 Agent">
            <template #prefix><Bot style="width: 14px; color: var(--text-3)" /></template>
          </Select>
          <div v-if="locked" class="hint">已有迭代记录的任务不能更换 Agent</div>
        </div>
        <div class="field"><label>任务名称 <span class="req">*</span></label><input v-model="f.name" class="input" maxlength="128" placeholder="例如：客服助手 · 自迭代" /></div>
      </div>

      <div class="field">
        <label>评测任务 <span class="req">*</span> <span class="hint" style="margin-left: auto; font-weight: 400">迭代的依据：评分、问题、修改意见与人工审核</span></label>
        <template v-if="loading"><div class="skeleton" style="height: 34px" /></template>
        <template v-else-if="usable.length">
          <Select v-model="f.evalTaskId" :options="evalOptions" searchable placeholder="选择评测任务">
            <template #prefix><ClipboardCheck style="width: 14px; color: var(--text-3)" /></template>
          </Select>
          <div v-if="curEval && !curCount" class="hint warn-hint"><AlertTriangle /> 这个评测任务还没有针对该 Agent 的评测结果。开启下面的「迭代前先执行评测」，或先去执行一次评测。</div>
        </template>
        <div v-else class="need-eval">
          <AlertTriangle />
          <div style="flex: 1">
            <div class="bold">{{ f.agentId ? '这个 Agent 还没有评测任务' : '请先选择 Agent' }}</div>
            <div class="small">RSI 自迭代以评测结果为依据，必须先有一个评测范围包含该 Agent 的评测任务。</div>
          </div>
          <RouterLink to="/evals" class="btn btn-sm btn-primary" @click="emit('close')">去创建评测任务</RouterLink>
        </div>
      </div>
    </fieldset>

    <fieldset class="fieldset">
      <legend>迭代策略</legend>
      <div class="form-row">
        <div class="field">
          <label>优化模型</label>
          <Select v-model="f.optimizerModelRef" :options="modelOptions" searchable placeholder="选择改写提示词的模型" />
          <div class="hint">负责归纳问题并改写提示词，建议使用能力较强的模型</div>
        </div>
        <div class="field">
          <label>采纳方式</label>
          <div class="apply-modes">
            <button type="button" :class="{ on: !f.autoApply }" @click="f.autoApply = false"><UserCheck /> 人工确认</button>
            <button type="button" :class="{ on: f.autoApply }" @click="f.autoApply = true"><Zap /> 自动采纳</button>
          </div>
          <div class="hint">{{ f.autoApply ? '新提示词直接保存为 Agent 的新版本，可随时在迭代记录里回滚' : '生成提案，对比改动并确认后才会保存为新版本' }}</div>
        </div>
      </div>
      <div class="form-row-3">
        <div class="field">
          <label>最少样本数</label>
          <input v-model.number="f.minSamples" type="number" min="1" max="300" class="input" />
          <div class="hint">新的评测结果少于这个数时本轮跳过</div>
        </div>
        <div class="field">
          <label>目标分</label>
          <input v-model.number="f.targetScore" type="number" min="1" max="100" class="input" />
          <div class="hint">平均分达到后不再改动提示词</div>
        </div>
        <div class="field">
          <label>迭代前先执行评测</label>
          <div class="en-box"><Switch v-model="f.runEvalFirst" :label="f.runEvalFirst ? '先跑一遍评测任务' : '只用已有评测结果'" /></div>
          <div class="hint">保证拿到当前版本的最新评分</div>
        </div>
      </div>
      <div class="field">
        <label>额外约束 <span class="hint" style="margin-left: auto; font-weight: 400">可选</span></label>
        <textarea v-model="f.extraInstruction" class="textarea" rows="2" maxlength="4000" placeholder="给优化模型的补充要求，例如：不要修改「输出格式」一节；提示词保持英文；总长度不超过 2000 字" />
      </div>
    </fieldset>

    <fieldset class="fieldset">
      <legend>迭代周期</legend>
      <CronPicker v-model:cron="f.cron" v-model:mode="f.cronMode" v-model:valid="cronValid" />
      <div class="row" style="margin: 12px 0; gap: 10px"><Switch v-model="f.enabled" label="保存后启用定时迭代" /><span class="hint">有提案等待确认时，定时迭代会暂停，处理后自动继续</span></div>
    </fieldset>

    <template #footer>
      <button class="btn" @click="emit('close')">取消</button>
      <button class="btn btn-primary" :disabled="saving || loading || !usable.length" @click="save">保存</button>
    </template>
  </Modal>
</template>

<style scoped>
.req { color: var(--red); }
.en-box { height: 34px; display: flex; align-items: center; padding: 0 12px; border: 1px solid var(--border); border-radius: var(--radius); }
.need-eval { display: flex; align-items: center; gap: 10px; padding: 12px 14px; border-radius: 12px; background: var(--orange-soft); color: var(--orange-text); }
.need-eval > svg { width: 18px; height: 18px; flex-shrink: 0; }
.need-eval .small { opacity: .9; margin-top: 2px; }
.warn-hint { display: flex; align-items: center; gap: 6px; color: var(--orange-text); }
.warn-hint svg { width: 13px; height: 13px; flex-shrink: 0; }
.apply-modes { display: flex; gap: 6px; padding: 3px; border-radius: 10px; background: var(--bg-muted); }
.apply-modes button { flex: 1; height: 28px; display: inline-flex; align-items: center; justify-content: center; gap: 6px; border: none; border-radius: 8px; background: transparent; cursor: pointer; font-size: 12.5px; font-weight: 600; color: var(--text-2); }
.apply-modes button svg { width: 13px; height: 13px; }
.apply-modes button.on { background: var(--bg-elev); color: var(--primary-text); box-shadow: var(--shadow-sm); }
</style>
