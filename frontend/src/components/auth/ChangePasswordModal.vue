<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Lock, Loader2, AlertTriangle, Check, X } from 'lucide-vue-next'
import Modal from '@/components/ui/Modal.vue'
import PasswordInput from '@/components/ui/PasswordInput.vue'
import { http } from '@/api/http'
import { toast } from '@/components/ui/toast'

const props = defineProps<{ open: boolean }>()
const emit = defineEmits<{ (e: 'close'): void }>()

const f = ref({ oldPassword: '', newPassword: '', confirm: '' })
const saving = ref(false)
const error = ref('')
const caps = ref(false)

// 每次打开都从空表单开始，不留上次输入
watch(() => props.open, (v) => {
  if (!v) return
  f.value = { oldPassword: '', newPassword: '', confirm: '' }
  error.value = ''
  caps.value = false
})

// 密码强度：与注册页同一套规则
const strength = computed(() => {
  const p = f.value.newPassword
  if (!p) return { level: 0, label: '' }
  let s = 0
  if (p.length >= 10) s++
  if (/[a-z]/.test(p) && /[A-Z]/.test(p)) s++
  if (/\d/.test(p) && /[A-Za-z]/.test(p)) s++
  if (/[^A-Za-z0-9]/.test(p)) s++
  if (p.length < 6) return { level: 1, label: '太短' }
  if (s <= 1) return { level: 1, label: '弱' }
  if (s === 2) return { level: 2, label: '中' }
  return { level: 3, label: '强' }
})
const sameAsOld = computed(() => !!f.value.newPassword && f.value.newPassword === f.value.oldPassword)
const matched = computed(() => !!f.value.confirm && f.value.newPassword === f.value.confirm)

async function submit() {
  error.value = ''
  if (!f.value.oldPassword) return (error.value = '请输入原密码')
  if (f.value.newPassword.length < 6) return (error.value = '新密码至少 6 位')
  if (sameAsOld.value) return (error.value = '新密码不能与原密码相同')
  if (!matched.value) return (error.value = '两次输入的新密码不一致')
  saving.value = true
  try {
    // 错误在弹窗里显示，不弹全局提示
    await http.put('/auth/password', { oldPassword: f.value.oldPassword, newPassword: f.value.newPassword }, { silent: true })
    toast.success('密码已修改')
    emit('close')
  } catch (e: any) {
    error.value = e.message || '修改失败，请稍后重试'
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <Modal :open="open" title="修改密码" subtitle="修改后当前设备保持登录，其他设备上的登录不受影响。" width="420px" @close="emit('close')">
    <form id="cpw-form" @submit.prevent="submit">
      <div class="field">
        <label>原密码 <span class="req">*</span></label>
        <PasswordInput v-model="f.oldPassword" has-prefix placeholder="当前密码" autocomplete="current-password" autofocus @caps="caps = $event">
          <template #prefix><Lock /></template>
        </PasswordInput>
      </div>
      <div class="field">
        <label>新密码 <span class="req">*</span></label>
        <PasswordInput v-model="f.newPassword" has-prefix placeholder="至少 6 位，不能与原密码相同" autocomplete="new-password" @caps="caps = $event">
          <template #prefix><Lock /></template>
        </PasswordInput>
        <div class="meter" :class="'l' + strength.level">
          <span /><span /><span />
          <em>{{ strength.label ? `强度：${strength.label}` : '建议混合大小写、数字与符号' }}</em>
        </div>
      </div>
      <div class="field">
        <label>确认新密码 <span class="req">*</span></label>
        <PasswordInput v-model="f.confirm" has-prefix placeholder="再输入一次" autocomplete="new-password" @caps="caps = $event">
          <template #prefix><Lock /></template>
        </PasswordInput>
        <div v-if="f.confirm" class="match" :class="{ ok: matched }">
          <Check v-if="matched" /><X v-else /> {{ matched ? '两次输入一致' : '两次输入不一致' }}
        </div>
      </div>
      <div v-if="caps" class="caps"><AlertTriangle /> 大写锁定已开启</div>
      <div v-if="error" class="notice notice-danger">{{ error }}</div>
    </form>
    <template #footer>
      <button class="btn" :disabled="saving" @click="emit('close')">取消</button>
      <button class="btn btn-primary" type="submit" form="cpw-form" :disabled="saving">
        <Loader2 v-if="saving" class="spin" /> {{ saving ? '保存中…' : '确认修改' }}
      </button>
    </template>
  </Modal>
</template>

<style scoped>
.meter { display: flex; align-items: center; gap: 4px; height: 16px; }
.meter span { width: 26px; height: 4px; border-radius: 2px; background: var(--border); transition: background .2s; }
.meter em { font-style: normal; font-size: 11.5px; color: var(--text-4); margin-left: 4px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.meter.l1 span:nth-child(1) { background: var(--red); }
.meter.l2 span:nth-child(-n+2) { background: var(--orange); }
.meter.l3 span { background: var(--green); }
.meter.l1 em { color: var(--red-text); }
.meter.l2 em { color: var(--orange-text); }
.meter.l3 em { color: var(--green-text); }
.match { display: flex; align-items: center; gap: 4px; height: 16px; font-size: 11.5px; color: var(--red-text); }
.match.ok { color: var(--green-text); }
.match svg { width: 12px; height: 12px; }
.caps { display: flex; align-items: center; gap: 6px; margin: -4px 0 12px; font-size: 12px; color: var(--orange-text); }
.caps svg { width: 13px; height: 13px; }
.notice { margin-top: 4px; }
</style>
