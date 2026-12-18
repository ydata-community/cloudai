<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Search, Download, Package } from 'lucide-vue-next'
import Modal from '@/components/ui/Modal.vue'
import AgentAvatar from '@/components/ui/AgentAvatar.vue'
import { agentApi } from '@/api/agent'

const props = defineProps<{ open: boolean }>()
const emit = defineEmits<{ (e: 'close'): void }>()

const agents = ref<any[]>([])
const loading = ref(false)
const q = ref('')
const picked = ref<string[]>([])

watch(() => props.open, async (v) => {
  if (!v) return
  q.value = ''
  picked.value = []
  loading.value = true
  try {
    agents.value = await agentApi.options()
  } finally {
    loading.value = false
  }
})

const shown = computed(() => {
  const k = q.value.trim().toLowerCase()
  if (!k) return agents.value
  return agents.value.filter((a) => `${a.name} ${a.identifier} ${a.description || ''}`.toLowerCase().includes(k))
})
const allShownPicked = computed(() => shown.value.length > 0 && shown.value.every((a) => picked.value.includes(a.id)))

function toggle(id: string) {
  const i = picked.value.indexOf(id)
  i >= 0 ? picked.value.splice(i, 1) : picked.value.push(id)
}
function toggleAll() {
  if (allShownPicked.value) picked.value = picked.value.filter((id) => !shown.value.some((a) => a.id === id))
  else shown.value.forEach((a) => { if (!picked.value.includes(a.id)) picked.value.push(a.id) })
}
function doExport() {
  if (!picked.value.length) return
  window.open(picked.value.length === 1 ? agentApi.exportUrl(picked.value[0]) : agentApi.exportManyUrl(picked.value))
  emit('close')
}
</script>

<template>
  <Modal :open="open" title="导出 Package" subtitle="选中的 Agent 打成一个 .zip，可在其他空间或其他 CloudAI 里用「导入 Package」导入。" width="560px" @close="emit('close')">
    <div class="note">
      <Package />
      <div>
        包里有：Agent 的完整配置、引用的技能文件；它们调用的 SubAgent 会自动一起导出。<br />
        不包含：凭据的值、MCP 插件配置、记忆库内容、模型 Provider，只记录名称，导入时按名称在目标空间里找。
      </div>
    </div>
    <div class="bar">
      <div class="search"><Search /><input v-model="q" placeholder="搜索名称或英文标识" /></div>
      <button class="btn btn-sm" :disabled="!shown.length" @click="toggleAll">{{ allShownPicked ? '取消全选' : '全选' }}</button>
    </div>
    <div class="list">
      <label v-for="a in shown" :key="a.id" class="item" :class="{ on: picked.includes(a.id) }">
        <input type="checkbox" :checked="picked.includes(a.id)" @change="toggle(a.id)" />
        <AgentAvatar :name="a.name" :avatar="a.avatar" :size="28" />
        <div class="meta">
          <div class="name ellipsis">{{ a.name }}</div>
          <div class="tiny muted mono ellipsis">{{ a.identifier }} · v{{ a.version }}</div>
        </div>
      </label>
      <div v-if="!loading && !shown.length" class="empty muted small">{{ agents.length ? '没有匹配的 Agent' : '当前空间还没有可导出的 Agent' }}</div>
    </div>
    <template #footer>
      <span class="muted small" style="margin-right: auto">已选 {{ picked.length }} 个</span>
      <button class="btn" @click="emit('close')">取消</button>
      <button class="btn btn-primary" :disabled="!picked.length" @click="doExport"><Download /> 导出 .zip</button>
    </template>
  </Modal>
</template>

<style scoped>
.note { display: flex; gap: 10px; padding: 10px 12px; border-radius: 12px; background: var(--primary-soft, var(--bg-muted)); color: var(--text-2); font-size: 12.5px; line-height: 1.7; margin-bottom: 12px; }
.note svg { width: 16px; height: 16px; flex-shrink: 0; margin-top: 3px; color: var(--primary); }
.bar { display: flex; align-items: center; gap: 8px; margin-bottom: 8px; }
.search { flex: 1; display: flex; align-items: center; gap: 8px; height: 34px; padding: 0 12px; border: 1px solid var(--border); border-radius: 10px; }
.search:focus-within { border-color: var(--primary); box-shadow: var(--ring); }
.search svg { width: 14px; height: 14px; color: var(--text-4); }
.search input { flex: 1; border: none; outline: none; background: transparent; font-size: 13px; }
.list { max-height: 320px; overflow: auto; border: 1px solid var(--border); border-radius: 12px; padding: 4px; }
.item { display: flex; align-items: center; gap: 10px; padding: 8px 10px; border-radius: 10px; cursor: pointer; }
.item:hover { background: var(--bg-hover); }
.item.on { background: var(--primary-soft, var(--bg-hover)); }
.item input { accent-color: var(--primary); width: 15px; height: 15px; }
.meta { min-width: 0; flex: 1; }
.name { font-size: 13px; font-weight: 500; }
.empty { padding: 28px 0; text-align: center; }
</style>
