<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Play, Loader2, FileCode2, CheckCircle2, XCircle, Clock } from 'lucide-vue-next'
import Modal from '@/components/ui/Modal.vue'
import Switch from '@/components/ui/Switch.vue'
import CodeEditor from '@/components/ui/CodeEditor.vue'
import { agentApi } from '@/api/agent'
import { confirm, toast } from '@/components/ui/toast'

/** 编排配置 → 代码块：编写一个 Python 脚本，保存后 Agent 可把它当作工具 code_<名称> 调用 */
const props = defineProps<{ open: boolean; block: any | null; names: string[] }>()
const emit = defineEmits<{ (e: 'close'): void; (e: 'save', v: any): void }>()

const TEMPLATES = [
  {
    key: 'main', label: 'main(params) 函数',
    code: `"""说明这个代码块做什么（Agent 会结合「描述」决定何时调用）"""
import json


def main(params: dict):
    # params 是 Agent 调用时传入的 JSON 对象
    name = params.get("name", "world")
    # 返回值（dict / list / str / 数字）会作为工具结果交给 Agent
    return {"message": f"hello, {name}"}
`,
  },
  {
    key: 'script', label: '普通脚本',
    code: `# 普通脚本：整段代码直接执行；参数通过全局变量 INPUT（dict）读取，print 的内容即工具结果
import statistics

values = INPUT.get("values", [1, 2, 3, 4])
print({"count": len(values), "mean": statistics.mean(values), "max": max(values)})
`,
  },
  {
    key: 'file', label: '读写工作区文件',
    code: `"""读取工作目录里的 CSV，统计行数与列名，并把结果写回文件"""
import csv
import json
from pathlib import Path


def main(params: dict):
    path = Path(params.get("path", "data.csv"))  # 相对路径基于会话沙箱工作目录
    if not path.exists():
        return {"error": f"文件不存在: {path}"}
    with path.open(encoding="utf-8-sig", newline="") as f:
        rows = list(csv.reader(f))
    summary = {"file": str(path), "rows": max(len(rows) - 1, 0), "columns": rows[0] if rows else []}
    Path("summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), "utf-8")
    return summary
`,
  },
]

const f = ref<any>({ id: '', name: '', description: '', language: 'python', code: '', enabled: true, timeout: 60 })
const input = ref('{}')
const running = ref(false)
const result = ref<any>(null)

watch(() => props.open, (v) => {
  if (!v) return
  const b = props.block
  f.value = b
    ? { timeout: 60, enabled: true, language: 'python', description: '', ...JSON.parse(JSON.stringify(b)) }
    : { id: '', name: '', description: '', language: 'python', code: TEMPLATES[0].code, enabled: true, timeout: 60 }
  input.value = '{}'
  result.value = null
})

const nameError = computed(() => {
  const n = (f.value.name || '').trim()
  if (!n) return ''
  if (!/^[a-zA-Z_][a-zA-Z0-9_]{0,39}$/.test(n)) return '以字母或下划线开头，只能包含字母、数字、下划线（最长 40）'
  if (props.names.some((x) => x.toLowerCase() === n.toLowerCase())) return '已存在同名代码块'
  return ''
})
const lines = computed(() => (f.value.code || '').split('\n').length)

async function useTemplate(code: string) {
  if (f.value.code.trim() && f.value.code !== code && !TEMPLATES.some((t) => t.code === f.value.code)
    && !(await confirm({ title: '用模板替换当前代码？', message: '当前编辑的代码会被覆盖。', okText: '替换' }))) return
  f.value.code = code
}

function parseInput(): any {
  const t = input.value.trim()
  if (!t) return {}
  try {
    return JSON.parse(t)
  } catch {
    toast.warning('试运行参数不是合法的 JSON')
    return undefined
  }
}
async function run() {
  if (!f.value.code.trim()) return toast.warning('请先编写代码')
  const params = parseInput()
  if (params === undefined) return
  running.value = true
  result.value = null
  try {
    result.value = await agentApi.runCode({ code: f.value.code, input: params, timeout: Math.min(Number(f.value.timeout) || 30, 60) })
  } finally {
    running.value = false
  }
}

function save() {
  const v = f.value
  v.name = (v.name || '').trim()
  if (!v.name) return toast.warning('请填写代码块名称')
  if (nameError.value) return toast.warning(nameError.value)
  if (!v.code.trim()) return toast.warning('请编写代码')
  v.timeout = Math.max(5, Math.min(600, Number(v.timeout) || 60))
  emit('save', { ...v, id: v.id || `cb_${Date.now().toString(36)}${Math.random().toString(36).slice(2, 6)}`, language: 'python' })
  emit('close')
}
</script>

<template>
  <Modal :open="open" :title="block ? '编辑代码块' : '新建代码块'" subtitle="用 Python 编写一段脚本，保存后 Agent 可以把它当作工具直接调用。" width="920px" :close-on-mask="false" @close="emit('close')">
    <div class="cb-top">
      <div class="field" style="flex: 1.1">
        <label>名称 <span class="req">*</span><span v-if="f.name && !nameError" class="hint" style="margin-left: auto; font-weight: 400">工具名：<span class="mono">code_{{ f.name }}</span></span></label>
        <input v-model="f.name" class="input mono" placeholder="例如 calc_stats" maxlength="40" :class="{ bad: nameError }" />
        <span v-if="nameError" class="hint err">{{ nameError }}</span>
      </div>
      <div class="field" style="flex: 2">
        <label>描述</label>
        <input v-model="f.description" class="input" placeholder="告诉 Agent 什么时候调用它、需要哪些参数，例如：统计一组数字的均值和最大值，参数 values 为数字数组" maxlength="300" />
      </div>
      <div class="field" style="width: 110px">
        <label>超时 (秒)</label>
        <input v-model.number="f.timeout" type="number" min="5" max="600" class="input" />
      </div>
      <div class="field" style="width: 84px">
        <label>启用</label>
        <div class="en-box"><Switch v-model="f.enabled" /></div>
      </div>
    </div>

    <div class="cb-bar">
      <span class="lang"><FileCode2 /> Python 3</span>
      <span class="tiny muted">{{ lines }} 行 · Tab 缩进</span>
      <div class="spacer" />
      <span class="tiny muted">模板：</span>
      <button v-for="t in TEMPLATES" :key="t.key" type="button" class="tag tag-outline tpl" @click="useTemplate(t.code)">{{ t.label }}</button>
    </div>
    <CodeEditor v-model="f.code" height="320px" placeholder="# 在这里编写 Python 代码" />
    <div class="tiny muted" style="margin-top: 6px">
      定义 <span class="mono">main(params)</span> 时返回值即结果；否则整段脚本直接执行，用全局变量 <span class="mono">INPUT</span> 读取参数、<span class="mono">print</span> 输出结果。脚本运行在会话沙箱的工作目录中，可读写其中的文件，可使用标准库与运行环境里已安装的包。
    </div>

    <div class="cb-run">
      <div class="run-in">
        <div class="row" style="justify-content: space-between; margin-bottom: 6px">
          <span class="label">试运行参数（JSON）</span>
          <button type="button" class="btn btn-sm btn-soft" :disabled="running" @click="run"><Loader2 v-if="running" class="spin" /><Play v-else /> 试运行</button>
        </div>
        <textarea v-model="input" class="textarea mono" rows="4" spellcheck="false" placeholder='{"name": "CloudAI"}' />
      </div>
      <div class="run-out">
        <div class="row" style="gap: 8px; margin-bottom: 6px; min-height: 26px">
          <span class="label">运行结果</span>
          <template v-if="result">
            <span class="tag tag-round" :class="result.ok ? 'tag-green' : 'tag-red'"><CheckCircle2 v-if="result.ok" /><XCircle v-else />{{ result.timed_out ? '超时' : result.ok ? '成功' : `失败 · exit ${result.exit_code}` }}</span>
            <span class="tiny muted row" style="gap: 3px"><Clock style="width: 11px" />{{ result.duration_ms }} ms</span>
          </template>
        </div>
        <pre v-if="result" class="out"><template v-if="result.stdout">{{ result.stdout }}</template><span v-if="result.stderr" class="err-text">{{ result.stderr }}</span><span v-if="!result.stdout && !result.stderr" class="muted">（无输出）</span></pre>
        <div v-else class="out placeholder">{{ running ? '运行中…' : '点击「试运行」在临时沙箱里执行一次，不会影响任何会话' }}</div>
      </div>
    </div>

    <template #footer>
      <span class="tiny muted" style="margin-right: auto">确定后还需点击页面右上角「保存」才会生效</span>
      <button class="btn" @click="emit('close')">取消</button>
      <button class="btn btn-primary" @click="save">确定</button>
    </template>
  </Modal>
</template>

<style scoped>
.cb-top { display: flex; gap: 12px; align-items: flex-start; }
.input.bad { border-color: var(--red); }
.hint.err { color: var(--red-text); }
.en-box { height: 34px; display: flex; align-items: center; }
.cb-bar { display: flex; align-items: center; gap: 8px; margin: 2px 0 8px; flex-wrap: wrap; }
.lang { display: inline-flex; align-items: center; gap: 5px; height: 24px; padding: 0 9px; border-radius: 7px; background: var(--primary-soft); color: var(--primary-text); font-size: 12px; font-weight: 600; }
.lang svg { width: 13px; height: 13px; }
.tpl { cursor: pointer; }
.tpl:hover { border-color: var(--primary); color: var(--primary-text); }
.cb-run { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1.4fr); gap: 14px; margin-top: 14px; }
.run-in .textarea { min-height: 92px; font-size: 12px; }
.out { margin: 0; height: 92px; overflow: auto; padding: 9px 11px; border-radius: 10px; background: var(--bg-muted); border: 1px solid var(--border); font-family: var(--mono); font-size: 12px; line-height: 1.6; white-space: pre-wrap; word-break: break-word; color: var(--text-2); }
.out.placeholder { font-family: var(--font); color: var(--text-4); display: flex; align-items: center; justify-content: center; text-align: center; }
.err-text { color: var(--red-text); }
.tag svg { width: 11px; height: 11px; }
</style>
