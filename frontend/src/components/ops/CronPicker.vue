<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { CheckCircle2, X } from 'lucide-vue-next'
import { scheduleApi } from '@/api/schedule'
import { fmtTime } from '@/utils/format'

/** 执行周期选择：每小时 / 每天 / 工作日 / 每周 / 每月 / 自定义 Cron，实时预览后续触发时间 */
const props = defineProps<{ cron: string; mode: string }>()
const emit = defineEmits<{ (e: 'update:cron', v: string): void; (e: 'update:mode', v: string): void; (e: 'update:valid', v: boolean): void }>()

const MODES = [
  { k: 'hourly', l: '每小时' }, { k: 'daily', l: '每天' }, { k: 'workday', l: '工作日' },
  { k: 'weekly', l: '每周' }, { k: 'monthly', l: '每月' }, { k: 'cron', l: 'Cron' },
]
const WEEK = ['日', '一', '二', '三', '四', '五', '六']

const mode = ref('daily')
const hour = ref(2)
const minute = ref(0)
const weekdays = ref<number[]>([1])
const monthDay = ref(1)
const customCron = ref('0 2 * * *')
const next = ref<string[]>([])

function clamp(v: any, lo: number, hi: number) {
  const n = Math.floor(Number(v))
  return Number.isFinite(n) ? Math.min(hi, Math.max(lo, n)) : lo
}
const built = computed(() => {
  const mi = clamp(minute.value, 0, 59)
  const h = clamp(hour.value, 0, 23)
  switch (mode.value) {
    case 'hourly': return `${mi} * * * *`
    case 'daily': return `${mi} ${h} * * *`
    case 'workday': return `${mi} ${h} * * 1-5`
    case 'weekly': return `${mi} ${h} * * ${[...weekdays.value].sort().join(',') || '1'}`
    case 'monthly': return `${mi} ${h} ${clamp(monthDay.value, 1, 31)} * *`
    default: return customCron.value.trim()
  }
})

/** 外部值变化（打开弹窗、切换任务）时回填控件 */
function parse(c: string, m: string) {
  mode.value = MODES.some((x) => x.k === m) ? m : 'cron'
  customCron.value = c
  const p = c.split(/\s+/)
  minute.value = Number(p[0]) || 0
  hour.value = Number(p[1]) || 0
  weekdays.value = [1]
  monthDay.value = 1
  if (mode.value === 'weekly') weekdays.value = (p[4] || '1').split(',').map(Number).filter((n) => n >= 0 && n <= 6)
  if (mode.value === 'monthly') monthDay.value = Number(p[2]) || 1
}
watch(() => [props.cron, props.mode] as const, ([c, m]) => {
  if (c !== built.value || m !== mode.value) parse(c || '0 2 * * *', m || 'daily')
}, { immediate: true })

let timer: any
watch([built, mode], ([c, m]) => {
  if (c !== props.cron) emit('update:cron', c)
  if (m !== props.mode) emit('update:mode', m)
  clearTimeout(timer)
  timer = setTimeout(async () => {
    try { next.value = await scheduleApi.preview(c) } catch { next.value = [] }
    emit('update:valid', next.value.length > 0)
  }, 300)
}, { immediate: true })

const modeLabel = computed(() => (mode.value === 'cron' ? '自定义周期' : MODES.find((m) => m.k === mode.value)?.l + '执行'))
function toggleDay(d: number) {
  const i = weekdays.value.indexOf(d)
  if (i >= 0) weekdays.value.splice(i, 1)
  else weekdays.value.push(d)
}
</script>

<template>
  <div class="cron">
    <div class="modes">
      <button v-for="m in MODES" :key="m.k" type="button" :class="{ on: mode === m.k }" @click="mode = m.k">{{ m.l }}</button>
    </div>
    <div v-if="mode !== 'cron'" class="row" style="gap: 12px; align-items: flex-end; flex-wrap: wrap; margin-bottom: 12px">
      <div v-if="mode === 'weekly'" class="field" style="margin: 0">
        <label>星期</label>
        <div class="days"><button v-for="(d, i) in WEEK" :key="i" type="button" :class="{ on: weekdays.includes(i) }" @click="toggleDay(i)">{{ d }}</button></div>
      </div>
      <div v-if="mode === 'monthly'" class="field" style="margin: 0; width: 100px"><label>日期</label><input v-model.number="monthDay" type="number" min="1" max="31" class="input" /></div>
      <div class="field" style="margin: 0; width: 100px"><label>小时</label><input v-model.number="hour" type="number" min="0" max="23" class="input" :disabled="mode === 'hourly'" /></div>
      <div class="field" style="margin: 0; width: 100px"><label>分钟</label><input v-model.number="minute" type="number" min="0" max="59" class="input" /></div>
    </div>
    <div class="field">
      <label>Cron 表达式 <span class="hint" style="margin-left: auto; font-weight: 400">时区：Asia/Shanghai</span></label>
      <input v-if="mode === 'cron'" v-model="customCron" class="input mono big" placeholder="分 时 日 月 周，如 0 2 * * *" />
      <input v-else class="input mono big" :value="built" readonly />
    </div>
    <div class="next" :class="{ bad: !next.length }">
      <CheckCircle2 v-if="next.length" /><X v-else />
      <span class="bold">{{ next.length ? modeLabel : 'Cron 表达式无效' }}</span>
      <span v-if="next.length" class="muted">下次：{{ next.slice(0, 3).map((n) => fmtTime(n, false)).join('、') }}</span>
    </div>
  </div>
</template>

<style scoped>
.modes { display: flex; gap: 6px; margin-bottom: 14px; flex-wrap: wrap; }
.modes button { height: 34px; padding: 0 14px; border: none; border-radius: 10px; background: transparent; cursor: pointer; font-weight: 600; color: var(--text-2); }
.modes button.on { background: var(--primary-soft); color: var(--primary-text); }
.days { display: flex; gap: 4px; }
.days button { width: 32px; height: 32px; border-radius: 8px; border: 1px solid var(--border); background: var(--bg-elev); cursor: pointer; }
.days button.on { background: var(--primary); border-color: var(--primary); color: var(--on-primary); }
.input.big { height: 40px; background: var(--bg-muted); font-size: 14px; }
.next { display: flex; align-items: center; gap: 10px; padding: 12px 14px; border: 1px solid var(--border); border-radius: 12px; font-size: 13px; flex-wrap: wrap; }
.next svg { width: 16px; height: 16px; color: var(--primary); }
.next.bad svg { color: var(--red); }
</style>
