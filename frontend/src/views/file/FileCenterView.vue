<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { FileText, FileSpreadsheet, FileImage, FileCode, Upload, RefreshCw, Eye, Download, Trash2, MessageSquare, Plus, Loader2, Bot, NotebookPen, X, CheckSquare } from 'lucide-vue-next'
import { fileApi, SOURCE_TAG, type FileAgent } from '@/api/file'
import { useAuth } from '@/stores/auth'
import SearchInput from '@/components/ui/SearchInput.vue'
import Modal from '@/components/ui/Modal.vue'
import Pagination from '@/components/ui/Pagination.vue'
import Empty from '@/components/ui/Empty.vue'
import Select from '@/components/ui/Select.vue'
import AgentAvatar from '@/components/ui/AgentAvatar.vue'
import MarkdownView from '@/components/ui/MarkdownView.vue'
import { confirm, toast } from '@/components/ui/toast'
import { bytes, debounce, fmtTime } from '@/utils/format'

const auth = useAuth()
const router = useRouter()
const route = useRoute()
// 支持从其它页面带筛选条件跳转过来：/files?category=artifact&source=summary&agentId=xxx
const category = ref<'artifact' | 'session'>(route.query.category === 'artifact' ? 'artifact' : 'session')
const source = ref(typeof route.query.source === 'string' && route.query.source ? route.query.source : 'all')
const agentId = ref(typeof route.query.agentId === 'string' ? route.query.agentId : '')
const q = ref('')
const page = ref(1)
const size = 20
const rows = ref<any[]>([])
const total = ref(0)
const loading = ref(false)

async function load() {
  loading.value = true
  try {
    const r = await fileApi.list({ category: category.value, source: source.value, agentId: agentId.value, q: q.value, page: page.value, size })
    rows.value = r.records
    total.value = r.total
  } finally {
    loading.value = false
  }
}

// ------------------------------------------------------------ 按 Agent 筛选
const NO_AGENT = 'none'
const agentStat = ref<{ agents: FileAgent[]; none: number; total: number }>({ agents: [], none: 0, total: 0 })
async function loadAgents() {
  try {
    agentStat.value = await fileApi.agents(category.value)
  } catch { /* 筛选项加载失败不影响列表 */ }
}
const agentOptions = computed(() => {
  const st = agentStat.value
  const opts: { label: string; value: string; extra?: string; tag?: string }[] = [{ label: '全部 Agent', value: '', extra: String(st.total) }]
  for (const a of st.agents) opts.push({ label: a.name, value: a.id, extra: String(a.count ?? 0), tag: a.deleted ? '已删除' : undefined })
  if (st.none > 0) opts.push({ label: '未归属 Agent', value: NO_AGENT, extra: String(st.none) })
  // 从链接带进来的 Agent 在当前分类下没有文件时，也保留在选项里，避免下拉显示为空
  if (agentId.value && !opts.some((o) => o.value === agentId.value)) opts.push({ label: agentId.value === NO_AGENT ? '未归属 Agent' : '当前筛选的 Agent', value: agentId.value, extra: '0' })
  return opts
})
const curAgent = computed(() => agentStat.value.agents.find((a) => a.id === agentId.value))
function filterByAgent(id?: string) {
  agentId.value = id || ''
}
function reload() {
  load()
  loadAgents()
}

onMounted(reload)
watch(q, debounce(() => { page.value = 1; clearPicked(); load() }, 300))
watch(category, () => { source.value = 'all'; agentId.value = ''; page.value = 1; clearPicked(); reload() })
watch(source, () => { page.value = 1; clearPicked(); load() })
watch(agentId, () => { page.value = 1; clearPicked(); load() })

// ------------------------------------------------------------ 勾选与批量删除
// 勾选可以跨页累积；换分类 / 筛选条件 / 搜索词时清空，避免删到看不见的文件
const canEdit = computed(() => auth.can('file:edit'))
const picked = ref(new Map<string, string>())
const removing = ref(false)
const pagePicked = computed(() => rows.value.filter((f) => picked.value.has(f.id)).length)
const allPicked = computed(() => rows.value.length > 0 && pagePicked.value === rows.value.length)
const somePicked = computed(() => pagePicked.value > 0 && !allPicked.value)
function clearPicked() {
  if (picked.value.size) picked.value = new Map()
}
function togglePick(f: any) {
  const m = new Map(picked.value)
  if (m.has(f.id)) m.delete(f.id)
  else m.set(f.id, f.name)
  picked.value = m
}
function toggleAll() {
  const m = new Map(picked.value)
  if (allPicked.value) rows.value.forEach((f) => m.delete(f.id))
  else rows.value.forEach((f) => m.set(f.id, f.name))
  picked.value = m
}
async function removePicked() {
  const ids = [...picked.value.keys()]
  if (!ids.length || removing.value) return
  const names = [...picked.value.values()]
  const sample = names.slice(0, 3).map((n) => `「${n}」`).join('、') + (names.length > 3 ? ` 等 ${names.length} 个文件` : '')
  if (!(await confirm({ title: `删除选中的 ${ids.length} 个文件？`, message: `${sample}将被永久删除，无法恢复。`, danger: true, okText: `删除 ${ids.length} 个文件` }))) return
  removing.value = true
  try {
    const r = await fileApi.batchRemove(ids)
    if (r.failed?.length) toast.warning(`已删除 ${r.deleted} 个，${r.failed.length} 个删除失败`)
    else toast.success(`已删除 ${r.deleted} 个文件`)
    // 当前页被删空时退回到还有数据的最后一页
    const left = Math.max(0, total.value - r.deleted)
    page.value = Math.min(page.value, Math.max(1, Math.ceil(left / size)))
    picked.value = new Map((r.failed || []).map((x) => [x.id, x.name] as [string, string]))
    reload()
  } finally {
    removing.value = false
  }
}

const sources = computed(() => category.value === 'session'
  ? [{ k: 'all', l: '全部', i: null }, { k: 'manual', l: '手动上传', i: Upload }, { k: 'chat', l: '聊天附件', i: MessageSquare }]
  : [{ k: 'all', l: '全部', i: null }, { k: 'agent', l: 'Agent 产出', i: FileCode }, { k: 'summary', l: '对话总结', i: NotebookPen }])

function icon(f: any) {
  const n = (f.fileName || '').toLowerCase()
  if ((f.mimeType || '').startsWith('image/')) return { c: FileImage, t: 'img' }
  if (/\.(xlsx?|xlsm|csv)$/.test(n)) return { c: FileSpreadsheet, t: 'sheet' }
  if (/\.(json|py|js|ts|sql|ya?ml|sh)$/.test(n)) return { c: FileCode, t: 'code' }
  return { c: FileText, t: 'doc' }
}

// 预览
const pv = ref<any>(null)
const pvText = ref('')
const pvLoading = ref(false)
async function preview(f: any) {
  const isImg = (f.mimeType || '').startsWith('image/')
  const isText = /^text\/|json|yaml|javascript|x-python/.test(f.mimeType || '') || /\.(md|txt|csv|json|ya?ml|py|js|ts|sql|log)$/i.test(f.fileName)
  if (!isImg && !isText) return window.open(fileApi.url(f.id, true))
  pv.value = f
  pvText.value = ''
  if (isText) {
    pvLoading.value = true
    try { pvText.value = (await fileApi.text(f.id)).content } finally { pvLoading.value = false }
  }
}
async function remove(f: any) {
  if (!(await confirm({ title: `删除文件 ${f.name}？`, danger: true, okText: '删除' }))) return
  await fileApi.remove(f.id)
  toast.success('已删除')
  if (picked.value.has(f.id)) togglePick(f)
  if (page.value > 1 && rows.value.length <= 1) page.value--
  reload()
}

// 上传
const upOpen = ref(false)
const upFile = ref<File | null>(null)
const upName = ref('')
const uploading = ref(false)
const dragging = ref(false)
const fileEl = ref<HTMLInputElement | null>(null)
function pick(f?: File | null) {
  if (!f) return
  if (f.size > 100 * 1024 * 1024) return toast.error('文件超过 100MB')
  upFile.value = f
}
async function doUpload() {
  if (!upFile.value) return
  uploading.value = true
  try {
    await fileApi.upload(upFile.value, upName.value)
    toast.success('上传成功')
    upOpen.value = false
    upFile.value = null
    upName.value = ''
    if (category.value !== 'session') category.value = 'session'
    else reload()
  } finally {
    uploading.value = false
  }
}
</script>

<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">文件中心</h1>
        <div class="page-sub">产物文件与会话文件统一管理</div>
      </div>
      <div class="segmented">
        <button :class="{ active: category === 'artifact' }" @click="category = 'artifact'">产物文件</button>
        <button :class="{ active: category === 'session' }" @click="category = 'session'">会话文件</button>
      </div>
    </div>
    <div class="toolbar" style="margin-bottom: 12px">
      <div class="segmented">
        <button v-for="s in sources" :key="s.k" :class="{ active: source === s.k }" @click="source = s.k"><component :is="s.i" v-if="s.i" /> {{ s.l }}</button>
      </div>
      <Select v-model="agentId" :options="agentOptions" searchable search-placeholder="搜索 Agent…" :min-width="240" class="agent-filter">
        <template #trigger="{ current }">
          <span class="af-trigger" :class="{ on: !!agentId }">
            <AgentAvatar v-if="curAgent" :name="curAgent.name" :avatar="curAgent.avatar" :size="18" :radius="5" />
            <Bot v-else />
            <span class="ellipsis">{{ agentId ? current?.label : '按 Agent 筛选' }}</span>
          </span>
        </template>
      </Select>
      <button v-if="agentId" class="icon-btn" title="清除 Agent 筛选" @click="filterByAgent()"><X /></button>
      <div class="spacer" />
      <SearchInput v-model="q" placeholder="按名称或文件名搜索" width="260px" />
      <button v-if="auth.can('file:edit')" class="btn btn-primary" @click="upOpen = true"><Plus /> 上传</button>
      <button class="icon-btn bordered" @click="reload"><RefreshCw :class="{ spin: loading }" /></button>
    </div>
    <Transition name="bulk">
      <div v-if="picked.size" class="bulk-bar" role="region" aria-label="批量操作">
        <CheckSquare class="bulk-ico" />
        <span>已选 <b>{{ picked.size }}</b> 个文件</span>
        <span v-if="picked.size > pagePicked" class="muted small">其中 {{ picked.size - pagePicked }} 个在其他页</span>
        <button v-if="!allPicked" class="link-btn" @click="toggleAll">全选本页</button>
        <div class="spacer" />
        <button class="btn btn-sm" :disabled="removing" @click="clearPicked">取消选择</button>
        <button class="btn btn-sm btn-danger" :disabled="removing" @click="removePicked"><Loader2 v-if="removing" class="spin" /><Trash2 v-else /> 批量删除</button>
      </div>
    </Transition>
    <div class="table-wrap">
      <table class="table">
        <thead><tr>
          <th v-if="canEdit" class="col-check">
            <input type="checkbox" class="cbx" :checked="allPicked" :indeterminate.prop="somePicked" :disabled="!rows.length" :title="allPicked ? '取消全选' : '全选本页'" aria-label="全选本页" @change="toggleAll" />
          </th>
          <th>名称</th><th>文件名</th><th>Agent</th><th>来源</th><th>大小</th><th>MIME 类型</th><th>{{ category === 'artifact' ? '产出时间' : '上传时间' }}</th><th class="actions">操作</th>
        </tr></thead>
        <tbody>
          <tr v-for="f in rows" :key="f.id" :class="{ picked: picked.has(f.id) }">
            <td v-if="canEdit" class="col-check">
              <input type="checkbox" class="cbx" :checked="picked.has(f.id)" :aria-label="`选择 ${f.name}`" @change="togglePick(f)" />
            </td>
            <td>
              <div class="row" style="gap: 8px">
                <component :is="icon(f).c" class="f-ico" :class="icon(f).t" />
                <div style="min-width: 0">
                  <div class="cell-main ellipsis" style="max-width: 260px">{{ f.name }}</div>
                  <button v-if="f.sessionId && category === 'artifact'" class="link-btn tiny" @click="router.push(`/sessions/${f.sessionId}`)">{{ f.sessionTitle || '查看会话' }} · v{{ f.version }}</button>
                </div>
              </div>
            </td>
            <td class="mono small ellipsis" style="max-width: 220px">{{ f.fileName }}</td>
            <td>
              <button v-if="f.agent" class="f-agent" :class="{ on: agentId === f.agent.id }" :title="`只看「${f.agent.name}」的文件`" @click="filterByAgent(f.agent.id)">
                <AgentAvatar :name="f.agent.name" :avatar="f.agent.avatar" :size="18" :radius="5" />
                <span class="ellipsis">{{ f.agent.name }}</span>
              </button>
              <span v-else class="faint small">—</span>
            </td>
            <td><span class="tag tag-round"><MessageSquare v-if="f.source === 'chat'" /><NotebookPen v-else-if="f.source === 'summary'" />{{ SOURCE_TAG[f.source] || f.source }}</span></td>
            <td class="small">{{ bytes(f.size) }}</td>
            <td class="small muted ellipsis" style="max-width: 200px" :title="f.mimeType">{{ f.mimeType }}</td>
            <td class="small">{{ fmtTime(f.createdAt) }}</td>
            <td class="actions">
              <button class="icon-btn" title="预览" @click="preview(f)"><Eye /></button>
              <a class="icon-btn" title="下载" :href="fileApi.url(f.id)"><Download /></a>
              <button v-if="auth.can('file:edit')" class="icon-btn danger" title="删除" @click="remove(f)"><Trash2 /></button>
            </td>
          </tr>
        </tbody>
      </table>
      <Empty v-if="!rows.length && !loading && (agentId || q || source !== 'all')" :icon="FileText" title="没有符合筛选条件的文件" desc="换一个 Agent、来源或搜索关键词试试">
        <button class="btn btn-soft btn-sm" style="margin-top: 8px" @click="agentId = ''; source = 'all'; q = ''">清除筛选</button>
      </Empty>
      <Empty v-else-if="!rows.length && !loading" :icon="FileText" :title="category === 'artifact' ? '暂无产物文件' : '暂无会话文件'" :desc="category === 'artifact' ? 'Agent 在会话中调用 artifact_save 保存的文件、对话总结文档会出现在这里' : '上传文件或在会话中发送附件'" />
    </div>
    <div class="table-foot"><span>共 {{ total }} 个文件</span><Pagination v-model:page="page" :size="size" :total="total" @change="load" /></div>

    <Modal :open="upOpen" title="上传文件" width="440px" @close="upOpen = false">
      <div class="label" style="margin-bottom: 6px">文件</div>
      <div
        class="drop" :class="{ dragging, has: upFile }"
        @click="fileEl?.click()" @dragover.prevent="dragging = true" @dragleave="dragging = false"
        @drop.prevent="dragging = false; pick($event.dataTransfer?.files?.[0])"
      >
        <template v-if="upFile"><FileText class="d-ico" /><div class="bold">{{ upFile.name }}</div><div class="small muted">{{ bytes(upFile.size) }} · 点击更换</div></template>
        <template v-else><Plus class="d-ico" /><div class="muted">点击选择文件，最大 100MB</div></template>
      </div>
      <input ref="fileEl" type="file" hidden @change="pick(($event.target as HTMLInputElement).files?.[0])" />
      <div class="field" style="margin-top: 14px"><label>显示名称</label><input v-model="upName" class="input" placeholder="可选，留空则使用文件名" /></div>
      <template #footer>
        <button class="btn" @click="upOpen = false">取消</button>
        <button class="btn btn-primary" :disabled="!upFile || uploading" @click="doUpload"><Loader2 v-if="uploading" class="spin" /> 上传</button>
      </template>
    </Modal>

    <Modal :open="!!pv" :title="pv?.name" :subtitle="`${pv?.fileName} · ${bytes(pv?.size)}`" width="860px" @close="pv = null">
      <img v-if="(pv?.mimeType || '').startsWith('image/')" :src="fileApi.url(pv.id, true)" class="pv-img" />
      <div v-else-if="pvLoading" class="skeleton" style="height: 16px; width: 50%" />
      <MarkdownView v-else-if="/\.md$/i.test(pv?.fileName || '')" :source="pvText" />
      <pre v-else class="code-soft" style="max-height: 60vh">{{ pvText }}</pre>
      <template #footer><a class="btn" :href="pv ? fileApi.url(pv.id) : '#'"><Download /> 下载</a></template>
    </Modal>
  </div>
</template>

<style scoped>
.col-check { width: 36px; padding-right: 0 !important; }
.cbx { width: 15px; height: 15px; margin: 0; display: block; cursor: pointer; accent-color: var(--primary); }
.cbx:disabled { cursor: not-allowed; }
.table tbody tr.picked, .table tbody tr.picked:hover { background: var(--primary-soft); }
.bulk-bar {
  display: flex; align-items: center; gap: 10px; min-height: 42px; margin-bottom: 10px; padding: 6px 8px 6px 14px;
  border: 1px solid var(--primary-soft-2); border-radius: var(--radius-md); background: var(--primary-soft); color: var(--text); font-size: 13px;
}
.bulk-bar b { color: var(--primary-text); font-weight: 700; }
.bulk-ico { width: 16px; height: 16px; color: var(--primary); flex-shrink: 0; }
.bulk-enter-active, .bulk-leave-active { transition: opacity .15s, transform .15s; }
.bulk-enter-from, .bulk-leave-to { opacity: 0; transform: translateY(-4px); }
.f-ico { width: 16px; height: 16px; color: var(--text-3); flex-shrink: 0; }
.f-ico.sheet { color: var(--primary); }
.f-ico.img { color: var(--primary); }
.f-ico.code { color: var(--purple); }
.tag svg { width: 11px; height: 11px; }
.agent-filter { width: 210px; }
.af-trigger { display: inline-flex; align-items: center; gap: 6px; flex: 1; min-width: 0; color: var(--text-2); }
.af-trigger.on { color: var(--text); font-weight: 600; }
.af-trigger > svg { width: 15px; height: 15px; flex-shrink: 0; color: var(--text-3); }
.f-agent { display: inline-flex; align-items: center; gap: 6px; max-width: 170px; padding: 2px 8px 2px 3px; border: 1px solid transparent; border-radius: 999px; background: transparent; font-size: 12.5px; color: var(--text-2); cursor: pointer; }
.f-agent:hover { background: var(--bg-hover); color: var(--text); }
.f-agent.on { background: var(--primary-soft); color: var(--primary-text, var(--primary)); }
.drop { border: 1.5px dashed var(--border-strong); border-radius: 12px; padding: 30px 16px; display: flex; flex-direction: column; align-items: center; gap: 6px; cursor: pointer; text-align: center; transition: border-color .15s, background .15s; }
.drop:hover, .drop.dragging { border-color: var(--primary); background: var(--primary-soft); }
.d-ico { width: 26px; height: 26px; color: var(--text-3); }
.pv-img { max-width: 100%; border-radius: 10px; }
</style>
