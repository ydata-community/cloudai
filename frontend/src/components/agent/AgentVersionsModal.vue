<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RotateCcw, Loader2 } from 'lucide-vue-next'
import Modal from '@/components/ui/Modal.vue'
import Select from '@/components/ui/Select.vue'
import Empty from '@/components/ui/Empty.vue'
import PromptDiff from '@/components/rsi/PromptDiff.vue'
import { agentApi } from '@/api/agent'
import { fmtTime } from '@/utils/format'
import { confirm, toast } from '@/components/ui/toast'

/**
 * Agent 版本历史：查看每次保存的配置快照、对比任意两个版本的改动、回滚到历史版本。
 * 回滚不删除任何历史：把所选版本的配置另存为新版本，回滚本身也可以再回滚。
 * 快照只包含配置（提示词、模型、工具等），名称、描述、头像不随版本变化。
 */
type Ver = { version: number; note?: string; createdAt: string; createdBy?: any }

const props = defineProps<{ open: boolean; agentId: string; versions: Ver[]; current: number; canEdit: boolean; dirty: boolean }>()
const emit = defineEmits<{ (e: 'close'): void; (e: 'rolled-back', version: number): void }>()

const selected = ref<number | null>(null)
/** 对比基准；null = 与空配置对比（首个版本） */
const base = ref<number | null>(null)
const tab = ref<'diff' | 'config'>('diff')
const cache = ref<Record<number, any>>({})
const loading = ref(false)
const rolling = ref(false)

const sorted = computed(() => [...(props.versions || [])].sort((a, b) => b.version - a.version))

watch(() => props.open, (v) => {
  if (!v) return
  cache.value = {}
  tab.value = 'diff'
  pick(sorted.value[0]?.version ?? null)
})

/** 选中一个版本，默认和它的上一个版本对比 */
function pick(v: number | null) {
  selected.value = v
  const prev = v == null ? undefined : sorted.value.find((x) => x.version < v)
  base.value = prev ? prev.version : null
}

async function ensure(v: number | null) {
  if (v == null || cache.value[v] !== undefined) return
  const r = await agentApi.version(props.agentId, v)
  cache.value = { ...cache.value, [v]: r.config || {} }
}
watch([selected, base], async () => {
  if (!props.open) return
  loading.value = true
  try {
    await Promise.all([ensure(selected.value), ensure(base.value)])
  } finally {
    loading.value = false
  }
})

function label(v: number) {
  return `v${v}${v === props.current ? '（当前）' : ''}`
}
function who(u: any) {
  return u?.displayName || u?.username || '—'
}
const baseOptions = computed(() => sorted.value.filter((x) => x.version !== selected.value).map((x) => ({ label: label(x.version), value: x.version })))
const selCfg = computed(() => (selected.value != null ? cache.value[selected.value] : undefined))
const baseCfg = computed(() => (base.value != null ? cache.value[base.value] : undefined))

// ---------------- 对比 ----------------
const LABELS: Record<string, string> = {
  prompt: '人设与回复逻辑', model: '模型', runtime: '运行环境', builtinTools: '内置工具', skills: 'Skills', mcpServers: 'MCP',
  cliPlugins: 'CLI', memoryStores: '记忆库', memoryEnabled: '长期记忆', subAgents: 'SubAgents', envVars: '环境变量', hooks: 'Hooks',
  codeBlocks: '代码块', schedule: '会话方式（定时任务）', channel: '会话方式（消息通道）', metadata: '元数据',
}
/** 对象按键名排序，保证两个版本的 JSON 文本可以逐行对比 */
function stable(v: any): any {
  if (Array.isArray(v)) return v.map(stable)
  if (v && typeof v === 'object') return Object.fromEntries(Object.keys(v).sort().map((k) => [k, stable(v[k])]))
  return v
}
function isEmpty(v: any) {
  return v == null || v === '' || (Array.isArray(v) && !v.length) || (typeof v === 'object' && !Array.isArray(v) && !Object.keys(v).length)
}
/** 除提示词外的编排配置 */
function rest(c: any) {
  if (!c) return ''
  const { prompt: _p, ...o } = c
  return JSON.stringify(stable(o), null, 2)
}
const changed = computed<string[]>(() => {
  if (!selCfg.value || base.value == null || !baseCfg.value) return []
  const a = baseCfg.value
  const b = selCfg.value
  const keys = [...new Set([...Object.keys(a), ...Object.keys(b)])]
  return keys
    .filter((k) => !(isEmpty(a[k]) && isEmpty(b[k])) && JSON.stringify(stable(a[k])) !== JSON.stringify(stable(b[k])))
    .map((k) => LABELS[k] || k)
})

// ---------------- 回滚 ----------------
async function rollback() {
  const v = selected.value
  if (v == null || v === props.current) return
  const ok = await confirm({
    title: `回滚到 v${v}？`,
    message: `会把 v${v} 的配置（提示词、模型、工具、Skills 等）另存为新版本 v${props.current + 1}。历史版本都会保留，之后还可以再回滚；名称、描述和头像不受影响。${props.dirty ? '编辑页里还没保存的修改会被丢弃。' : ''}`,
    okText: '回滚',
    danger: props.dirty,
  })
  if (!ok) return
  rolling.value = true
  try {
    const r = await agentApi.rollback(props.agentId, v)
    toast.success(`已恢复 v${v} 的配置，保存为 v${r.version}`)
    emit('rolled-back', r.version)
  } finally {
    rolling.value = false
  }
}
</script>

<template>
  <Modal :open="open" title="版本历史" :subtitle="`共 ${sorted.length} 个版本，每次保存生成一个版本。可以对比任意两个版本的改动，或回滚到历史版本。`" width="1080px" flush @close="emit('close')">
    <div class="vh">
      <aside class="vh-list">
        <button v-for="x in sorted" :key="x.version" class="vh-item" :class="{ active: x.version === selected }" @click="pick(x.version)">
          <div class="vh-row">
            <span class="mono vh-no">v{{ x.version }}</span>
            <span v-if="x.version === current" class="tag tag-green">当前</span>
            <span class="spacer" />
            <span class="tiny muted">{{ fmtTime(x.createdAt, false) }}</span>
          </div>
          <div class="tiny vh-note" :title="x.note || ''">{{ x.note || '保存' }}</div>
          <div class="tiny muted">{{ who(x.createdBy) }}</div>
        </button>
        <Empty v-if="!sorted.length" title="暂无版本" compact />
      </aside>

      <section class="vh-main">
        <template v-if="selected != null">
          <div class="vh-bar">
            <div class="vh-tabs">
              <button :class="{ active: tab === 'diff' }" @click="tab = 'diff'">改动对比</button>
              <button :class="{ active: tab === 'config' }" @click="tab = 'config'">完整配置</button>
            </div>
            <template v-if="tab === 'diff'">
              <span class="small muted">从</span>
              <Select v-if="baseOptions.length" v-model="base" :options="baseOptions" size="sm" style="width: 130px" />
              <span v-else class="small">空配置</span>
              <span class="small muted">到 {{ label(selected) }}</span>
            </template>
            <span class="spacer" />
            <button
              v-if="canEdit"
              class="btn btn-sm"
              :disabled="selected === current || rolling"
              :title="selected === current ? '已经是当前版本' : `把 v${selected} 的配置另存为新版本`"
              @click="rollback"
            >
              <Loader2 v-if="rolling" class="spin" /><RotateCcw v-else /> 回滚到此版本
            </button>
          </div>

          <div class="vh-scroll">
            <div v-if="!selCfg" class="vh-pad small muted">{{ loading ? '加载中…' : '没有读到这个版本的配置' }}</div>
            <div v-else-if="tab === 'diff'" class="vh-pad">
              <div class="vh-changed">
                <template v-if="base == null"><span class="small muted">首个版本，与空配置对比</span></template>
                <template v-else>
                  <span class="small muted">相比 {{ label(base) }}：</span>
                  <span v-for="k in changed" :key="k" class="tag">{{ k }}</span>
                  <span v-if="!changed.length" class="small muted">配置没有改动</span>
                </template>
              </div>
              <h4 class="vh-h">人设与回复逻辑</h4>
              <PromptDiff :old-text="baseCfg?.prompt || ''" :new-text="selCfg.prompt || ''" />
              <h4 class="vh-h">编排配置</h4>
              <PromptDiff :old-text="rest(baseCfg)" :new-text="rest(selCfg)" />
            </div>
            <div v-else class="vh-pad">
              <h4 class="vh-h">人设与回复逻辑</h4>
              <pre class="vh-pre">{{ selCfg.prompt || '（空）' }}</pre>
              <h4 class="vh-h">编排配置</h4>
              <pre class="vh-pre">{{ rest(selCfg) }}</pre>
            </div>
          </div>
        </template>
        <Empty v-else title="选择左侧的版本查看" compact />
      </section>
    </div>
  </Modal>
</template>

<style scoped>
.vh { display: flex; height: min(72vh, 720px); border-top: 1px solid var(--divider); }
.vh-list { width: 250px; flex-shrink: 0; overflow: auto; border-right: 1px solid var(--divider); padding: 8px; display: flex; flex-direction: column; gap: 4px; }
.vh-item { text-align: left; border: 1px solid transparent; background: none; border-radius: 10px; padding: 8px 10px; cursor: pointer; font-family: inherit; color: var(--text); display: flex; flex-direction: column; gap: 3px; }
.vh-item:hover { background: var(--bg-muted); }
.vh-item.active { background: color-mix(in srgb, var(--primary) 10%, transparent); border-color: color-mix(in srgb, var(--primary) 35%, transparent); }
.vh-row { display: flex; align-items: center; gap: 6px; }
.vh-no { font-weight: 700; font-size: 13px; }
.vh-note { color: var(--text-2); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.vh-main { flex: 1; min-width: 0; display: flex; flex-direction: column; }
.vh-bar { display: flex; align-items: center; gap: 8px; padding: 10px 16px; border-bottom: 1px solid var(--divider); }
.vh-tabs { display: inline-flex; border: 1px solid var(--border); border-radius: 8px; overflow: hidden; margin-right: 6px; }
.vh-tabs button { border: none; background: none; padding: 4px 10px; font-size: 12.5px; cursor: pointer; color: var(--text-3); font-family: inherit; }
.vh-tabs button.active { background: var(--bg-muted); color: var(--text); font-weight: 600; }
.vh-scroll { flex: 1; min-height: 0; overflow: auto; }
.vh-pad { padding: 12px 16px 16px; }
.vh-changed { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; }
.vh-h { font-size: 13px; font-weight: 650; margin: 14px 0 8px; }
.vh-pre { margin: 0; padding: 10px 12px; border: 1px solid var(--border); border-radius: 12px; background: var(--bg-muted); font-family: var(--mono); font-size: 12.5px; line-height: 1.65; white-space: pre-wrap; word-break: break-word; max-height: 46vh; overflow: auto; }
</style>
