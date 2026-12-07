<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Copy, Download, FolderOpen, RefreshCw, Sparkles, AlertTriangle, FileText } from 'lucide-vue-next'
import { sessionApi, type ModelOption } from '@/api/session'
import { fileApi } from '@/api/file'
import Modal from '@/components/ui/Modal.vue'
import Select from '@/components/ui/Select.vue'
import MarkdownView from '@/components/ui/MarkdownView.vue'
import { copyText } from '@/utils/format'
import { toast } from '@/components/ui/toast'

/** 历史对话 → Markdown 总结文档：生成后自动存入文件中心，可预览 / 复制 / 下载 */
const props = defineProps<{ open: boolean; sessionId: string | null; title?: string; models: ModelOption[] }>()
const emit = defineEmits<{ (e: 'close'): void }>()

interface Result { content: string; mode: 'llm' | 'outline'; model?: string; notice?: string; rounds: number; fileId: string; fileName: string }

const loading = ref(false)
const error = ref('')
const result = ref<Result | null>(null)
const modelRef = ref('')
const view = ref<'preview' | 'source'>('preview')
let ticket = 0

const modelOptions = computed(() => [
  { label: '跟随会话模型', value: '' },
  ...props.models.flatMap((g) => g.models.map((m) => ({ label: m.displayName || m.modelId, value: m.ref, group: g.providerName }))),
])

async function generate() {
  if (!props.sessionId || loading.value) return
  const my = ++ticket
  loading.value = true
  error.value = ''
  try {
    const r = await sessionApi.summary(props.sessionId, modelRef.value || undefined)
    if (my !== ticket) return
    result.value = r
    view.value = 'preview'
  } catch (e: any) {
    if (my !== ticket) return
    error.value = e?.message || '生成失败'
  } finally {
    if (my === ticket) loading.value = false
  }
}

watch(() => [props.open, props.sessionId], ([o]) => {
  if (!o) { ticket++; loading.value = false; return }
  result.value = null
  error.value = ''
  modelRef.value = ''
  generate()
}, { immediate: true })

function copy() {
  if (!result.value) return
  copyText(result.value.content)
  toast.success('Markdown 已复制')
}
function download() {
  if (!result.value) return
  const a = document.createElement('a')
  a.href = fileApi.url(result.value.fileId)
  a.download = result.value.fileName
  document.body.appendChild(a)
  a.click()
  a.remove()
}
</script>

<template>
  <Modal :open="open" title="生成对话总结" :subtitle="title ? `会话：${title}` : undefined" width="780px" :close-on-mask="false" @close="emit('close')">
    <div class="sum">
      <div v-if="loading" class="sum-state">
        <Sparkles class="sum-spark" />
        <div class="bold">正在阅读对话并整理总结…</div>
        <div class="muted small">对话越长耗时越久，通常需要十几秒到一分钟，请不要关闭窗口</div>
      </div>

      <div v-else-if="error" class="sum-state">
        <AlertTriangle class="sum-err" />
        <div class="bold">生成失败</div>
        <div class="muted small">{{ error }}</div>
        <button class="btn btn-soft btn-sm" style="margin-top: 6px" @click="generate"><RefreshCw /> 重试</button>
      </div>

      <template v-else-if="result">
        <div v-if="result.notice" class="notice notice-warn"><AlertTriangle /> <span>{{ result.notice }}</span></div>
        <div class="sum-bar">
          <span class="tag" :class="result.mode === 'llm' ? 'tag-purple' : 'tag-orange'">{{ result.mode === 'llm' ? '模型总结' : '提纲版' }}</span>
          <span v-if="result.model" class="tag tag-mono">{{ result.model }}</span>
          <span class="muted small">共 {{ result.rounds }} 轮对话</span>
          <div class="spacer" />
          <div class="segmented mini">
            <button :class="{ active: view === 'preview' }" @click="view = 'preview'">预览</button>
            <button :class="{ active: view === 'source' }" @click="view = 'source'">Markdown</button>
          </div>
        </div>
        <div class="sum-body">
          <MarkdownView v-if="view === 'preview'" :source="result.content" compact />
          <pre v-else class="sum-src">{{ result.content }}</pre>
        </div>
        <div class="sum-saved">
          <FileText />
          <span class="ellipsis">已保存到文件中心：<b>{{ result.fileName }}</b></span>
          <RouterLink to="/files?category=artifact&source=summary" class="link-btn" @click="emit('close')"><FolderOpen /> 去文件中心查看</RouterLink>
        </div>
      </template>
    </div>

    <template #footer>
      <div class="sum-foot">
        <span class="muted small">总结模型</span>
        <Select v-model="modelRef" :options="modelOptions" size="sm" :min-width="220" style="width: 200px" />
        <button class="btn btn-soft btn-sm" :disabled="loading" @click="generate"><RefreshCw :class="{ spin: loading }" /> 重新生成</button>
        <div class="spacer" />
        <button class="btn btn-soft" :disabled="!result || loading" @click="copy"><Copy /> 复制</button>
        <button class="btn btn-primary" :disabled="!result || loading" @click="download"><Download /> 下载 .md</button>
      </div>
    </template>
  </Modal>
</template>

<style scoped>
.sum { min-height: 320px; display: flex; flex-direction: column; gap: 10px; }
.sum-state { flex: 1; min-height: 300px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 6px; text-align: center; }
.sum-spark { width: 30px; height: 30px; color: var(--primary); animation: sum-pulse 1.4s ease-in-out infinite; }
.sum-err { width: 28px; height: 28px; color: var(--orange); }
@keyframes sum-pulse { 0%, 100% { transform: scale(.9); opacity: .55; } 50% { transform: scale(1.12); opacity: 1; } }
.notice { align-items: flex-start; line-height: 1.6; }
.notice svg { margin-top: 2px; }
.sum-bar { display: flex; align-items: center; gap: 8px; }
.segmented.mini { padding: 2px; }
.segmented.mini button { height: 22px; padding: 0 9px; font-size: 12px; }
.sum-body { border: 1px solid var(--border); border-radius: 12px; padding: 16px 20px; max-height: 52vh; overflow: auto; background: var(--bg-elev); }
.sum-body :deep(h1) { font-size: 20px; }
.sum-body :deep(h2) { font-size: 16px; }
.sum-src { margin: 0; font-family: var(--mono); font-size: 12.5px; line-height: 1.7; white-space: pre-wrap; word-break: break-word; color: var(--text); }
.sum-saved { display: flex; align-items: center; gap: 8px; font-size: 12.5px; color: var(--text-2); }
.sum-saved > svg { width: 14px; height: 14px; color: var(--green); flex-shrink: 0; }
.sum-saved .ellipsis { flex: 1; min-width: 0; }
.sum-saved .link-btn { display: inline-flex; align-items: center; gap: 4px; flex-shrink: 0; }
.sum-saved .link-btn svg { width: 13px; height: 13px; }
.sum-foot { display: flex; align-items: center; gap: 8px; width: 100%; }
</style>
