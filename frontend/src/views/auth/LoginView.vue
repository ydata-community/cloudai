<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  Bot, ShieldCheck, Boxes, Activity, User, Lock, Mail, Sun, Sunrise, Sunset, MoonStar,
  Check, X, ArrowRight, Loader2, AlertTriangle, UserRound,
} from 'lucide-vue-next'
import { useAuth } from '@/stores/auth'
import { http } from '@/api/http'
import { toast } from '@/components/ui/toast'
import PasswordInput from '@/components/ui/PasswordInput.vue'
import BrandLogo from '@/components/ui/BrandLogo.vue'
import { initials } from '@/utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuth()
const isRegister = computed(() => !!route.meta.register)
const isChange = computed(() => !!route.meta.changePassword)

const form = ref({ account: '', username: '', email: '', displayName: '', password: '', password2: '', oldPassword: '' })
const loading = ref(false)
const error = ref('')
const caps = ref(false)

// ---------------- 记住账号（只记账号和显示名，不保存密码） ----------------
const LAST_KEY = 'cloudai.lastLogin'
interface LastLogin { account: string; displayName: string }
function readLast(): LastLogin | null {
  try {
    const v = JSON.parse(localStorage.getItem(LAST_KEY) || 'null')
    return v && v.account ? { account: String(v.account), displayName: String(v.displayName || v.account) } : null
  } catch {
    return null
  }
}
const last = ref<LastLogin | null>(readLast())
const useLast = ref(!!last.value)
const remember = ref(true)
if (last.value) form.value.account = last.value.account
function switchAccount() {
  useLast.value = false
  form.value.account = ''
  form.value.password = ''
  error.value = ''
}
function saveLast(account: string) {
  if (remember.value) localStorage.setItem(LAST_KEY, JSON.stringify({ account, displayName: auth.user?.displayName || account }))
  else localStorage.removeItem(LAST_KEY)
}

// ---------------- 按时间段问候 ----------------
const now = ref(new Date())
let clock: any
onMounted(() => { clock = setInterval(() => (now.value = new Date()), 60_000) })
const period = computed(() => {
  const h = now.value.getHours()
  if (h < 5 || h >= 23) return { key: 'night', hello: '夜深了', tip: '定时任务会替你守着，忙完早点休息', icon: MoonStar }
  if (h < 11) return { key: 'morning', hello: '早上好', tip: '新的一天，让 Agent 先替你跑起来', icon: Sunrise }
  if (h < 13) return { key: 'noon', hello: '中午好', tip: '午间也有 Agent 在替你值守', icon: Sun }
  if (h < 18) return { key: 'afternoon', hello: '下午好', tip: '看看 Agent 今天完成了什么', icon: Sun }
  return { key: 'evening', hello: '晚上好', tip: '把重复的事交给 Agent，留点时间给自己', icon: Sunset }
})
const today = computed(() => {
  const d = now.value
  return `${d.getFullYear()} 年 ${d.getMonth() + 1} 月 ${d.getDate()} 日 · 星期${'日一二三四五六'[d.getDay()]}`
})
const title = computed(() => {
  if (isRegister.value) return '创建你的账号'
  if (isChange.value) return '修改密码'
  return useLast.value && last.value ? `欢迎回来，${last.value.displayName}` : '登录 CloudAI'
})
const subtitle = computed(() => {
  if (isRegister.value) return '登记邮箱与用户名即可开始，首位注册用户将成为系统管理员'
  if (isChange.value) return '验证账号和原密码后，设置新密码'
  return useLast.value && last.value ? period.value.tip : '使用用户名或邮箱登录'
})

// ---------------- 注册：密码强度与一致性 ----------------
const strength = computed(() => {
  const p = form.value.password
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
const matched = computed(() => !!form.value.password2 && form.value.password === form.value.password2)
// 修改密码：新密码不能与原密码相同（改密模式下 form.password 是新密码）
const sameAsOld = computed(() => isChange.value && !!form.value.password && form.value.password === form.value.oldPassword)

async function submit() {
  error.value = ''
  const f = form.value
  if (isRegister.value) {
    if (!f.username || !f.email || !f.displayName || !f.password) return (error.value = '请完整填写注册信息')
    if (f.password.length < 6) return (error.value = '密码至少 6 位')
    if (f.password !== f.password2) return (error.value = '两次输入的密码不一致')
  } else if (isChange.value) {
    if (!f.account || !f.oldPassword || !f.password || !f.password2) return (error.value = '请完整填写账号与密码')
    if (f.password.length < 6) return (error.value = '新密码至少 6 位')
    if (f.password === f.oldPassword) return (error.value = '新密码不能与原密码相同')
    if (f.password !== f.password2) return (error.value = '两次输入的新密码不一致')
  } else if (!f.account || !f.password) return (error.value = '请输入账号和密码')
  loading.value = true
  try {
    if (isRegister.value) {
      await auth.register({ username: f.username, email: f.email, displayName: f.displayName, password: f.password })
      saveLast(f.username)
    } else if (isChange.value) {
      // 未登录时改密：走不需要 token 的接口；失败原因显示在表单里，不弹全局提示
      await http.put('/auth/change-password', { account: f.account, oldPassword: f.oldPassword, newPassword: f.password }, { silent: true })
      toast.success('密码已修改，请用新密码登录')
      // 回到登录页：账号保留，密码栏由下面的 watch 清空
      await router.replace('/login')
      return
    } else {
      await auth.login(f.account, f.password)
      saveLast(f.account)
    }
    router.replace((route.query.redirect as string) || '/')
  } catch (e: any) {
    error.value = e.message
  } finally {
    loading.value = false
  }
}
watch([isRegister, isChange], ([reg, chg]) => {
  error.value = ''; caps.value = false; form.value.password = ''; form.value.password2 = ''; form.value.oldPassword = ''
  // 回到登录页时，界面显示的账号必须就是会提交的账号。表单里的账号不是记住的那个（比如刚给另一个账号改完密码），
  // 就显示账号输入框而不是「欢迎回来」卡片，否则会出现显示 A、实际登录 B
  if (!reg && !chg && last.value && form.value.account.toLowerCase() !== last.value.account.toLowerCase()) useLast.value = false
})

// ---------------- 左侧能力轮播 ----------------
const features = [
  { icon: Bot, title: 'Agent 定义', desc: '模型、提示词、工具、Skills 标准化封装与版本管理' },
  { icon: Boxes, title: '容器沙箱', desc: '按需创建会话与沙箱，隔离、安全、可控' },
  { icon: Activity, title: 'Session 事件流', desc: '每一步执行可观测、可追溯、可恢复' },
  { icon: ShieldCheck, title: '权限审计', desc: '空间隔离、角色权限、凭据加密存储' },
]
const active = ref(0)
let rot: any
function startRotate() {
  clearInterval(rot)
  rot = setInterval(() => (active.value = (active.value + 1) % features.length), 3800)
}
function pickFeature(i: number) { active.value = i; startRotate() }
onMounted(startRotate)
onUnmounted(() => { clearInterval(rot); clearInterval(clock) })
</script>

<template>
  <div class="auth" :class="'p-' + period.key">

    <div class="auth-hero">
      <span class="orb o1" /><span class="orb o2" /><span class="orb o3" />
      <div class="hero-brand">
        <div class="hero-logo"><BrandLogo alt="CloudAI" /></div>
        <div>
          <div class="hero-name">CloudAI</div>
          <div class="hero-sub">企业级 Agent 托管平台</div>
        </div>
      </div>

      <div class="hero-art">
        <span class="art-glow" />
        <BrandLogo class="art-img" kind="hero" />
      </div>

      <h1 class="hero-title">把个人助理升级为<br /><span class="grad">可托管、可复用、可治理</span>的生产级 Agent</h1>
      <div class="hero-feats">
        <button
          v-for="(f, i) in features" :key="f.title" type="button" class="feat" :class="{ on: i === active }"
          @mouseenter="pickFeature(i)" @focus="pickFeature(i)"
        >
          <component :is="f.icon" /><span>{{ f.title }}</span>
        </button>
      </div>
      <Transition name="swap" mode="out-in">
        <p :key="active" class="feat-desc">{{ features[active].desc }}</p>
      </Transition>
      <div class="hero-foot"><span>{{ today }}</span><span class="dot" /><span>标准化 · 可托管 · 可治理 · 可复用</span></div>
    </div>

    <div class="auth-panel">
      <form class="auth-card" @submit.prevent="submit">
        <BrandLogo class="card-logo" alt="CloudAI" />
        <div class="greet"><component :is="period.icon" /> {{ period.hello }}</div>
        <h2>{{ title }}</h2>
        <p class="sub">{{ subtitle }}</p>

        <template v-if="isRegister">
          <div class="form-row">
            <div class="field">
              <label>用户名 <span class="req">*</span></label>
              <div class="input-group"><User /><input v-model.trim="form.username" class="input" placeholder="字母开头，如 zhangsan" autocomplete="username" /></div>
            </div>
            <div class="field">
              <label>显示名 <span class="req">*</span></label>
              <div class="input-group"><UserRound /><input v-model.trim="form.displayName" class="input" placeholder="如 张三" /></div>
            </div>
          </div>
          <div class="field">
            <label>邮箱 <span class="req">*</span></label>
            <div class="input-group"><Mail /><input v-model.trim="form.email" class="input" type="email" placeholder="name@company.com" autocomplete="email" /></div>
          </div>
          <div class="form-row">
            <div class="field">
              <label>密码 <span class="req">*</span></label>
              <PasswordInput v-model="form.password" size="lg" has-prefix placeholder="至少 6 位" autocomplete="new-password" @caps="caps = $event">
                <template #prefix><Lock /></template>
              </PasswordInput>
              <div class="meter" :class="'l' + strength.level">
                <span /><span /><span />
                <em>{{ strength.label ? `强度：${strength.label}` : '建议混合大小写、数字与符号' }}</em>
              </div>
            </div>
            <div class="field">
              <label>确认密码 <span class="req">*</span></label>
              <PasswordInput v-model="form.password2" size="lg" has-prefix placeholder="再输入一次" autocomplete="new-password" @caps="caps = $event">
                <template #prefix><Lock /></template>
              </PasswordInput>
              <div v-if="form.password2" class="match" :class="{ ok: matched }">
                <Check v-if="matched" /><X v-else /> {{ matched ? '两次输入一致' : '两次输入不一致' }}
              </div>
              <div v-else class="match placeholder">点击右侧图标可查看密码</div>
            </div>
          </div>
        </template>

        <template v-else-if="isChange">
          <div class="field">
            <label>用户名 / 邮箱</label>
            <div class="input-group"><User /><input v-model.trim="form.account" class="input" placeholder="用户名或邮箱" autocomplete="username" autofocus /></div>
          </div>
          <div class="field">
            <label>原密码</label>
            <PasswordInput v-model="form.oldPassword" size="lg" has-prefix placeholder="当前密码" autocomplete="current-password" @caps="caps = $event">
              <template #prefix><Lock /></template>
            </PasswordInput>
          </div>
          <div class="form-row">
            <div class="field">
              <label>新密码 <span class="req">*</span></label>
              <PasswordInput v-model="form.password" size="lg" has-prefix placeholder="至少 6 位" autocomplete="new-password" @caps="caps = $event">
                <template #prefix><Lock /></template>
              </PasswordInput>
              <div class="meter" :class="['l' + strength.level, { dup: sameAsOld }]">
                <span /><span /><span />
                <em>{{ sameAsOld ? '不能与原密码相同' : strength.label ? `强度：${strength.label}` : '建议混合多种字符' }}</em>
              </div>
            </div>
            <div class="field">
              <label>确认新密码 <span class="req">*</span></label>
              <PasswordInput v-model="form.password2" size="lg" has-prefix placeholder="再输入一次" autocomplete="new-password" @caps="caps = $event">
                <template #prefix><Lock /></template>
              </PasswordInput>
              <div v-if="form.password2" class="match" :class="{ ok: matched }">
                <Check v-if="matched" /><X v-else /> {{ matched ? '两次输入一致' : '两次输入不一致' }}
              </div>
              <div v-else class="match placeholder">点击右侧图标可查看密码</div>
            </div>
          </div>
        </template>

        <template v-else>
          <div v-if="useLast && last" class="who">
            <span class="who-avatar">{{ initials(last.displayName) }}</span>
            <div class="who-main">
              <div class="who-name ellipsis">{{ last.displayName }}</div>
              <div class="who-acc ellipsis">{{ last.account }}</div>
            </div>
            <button type="button" class="who-switch" @click="switchAccount">切换账号</button>
          </div>
          <div v-else class="field">
            <label>用户名 / 邮箱</label>
            <div class="input-group"><User /><input v-model.trim="form.account" class="input" placeholder="用户名或邮箱" autocomplete="username" autofocus /></div>
          </div>
          <div class="field">
            <label>密码<button type="button" class="label-link" @click="router.push('/change-password')">修改密码</button></label>
            <PasswordInput v-model="form.password" size="lg" has-prefix placeholder="密码" autocomplete="current-password" :autofocus="useLast" @caps="caps = $event">
              <template #prefix><Lock /></template>
            </PasswordInput>
          </div>
          <label class="remember"><input v-model="remember" type="checkbox" /> <span>记住账号</span><em>仅保存账号，不保存密码</em></label>
        </template>

        <div v-if="caps" class="caps"><AlertTriangle /> 大写锁定已开启</div>
        <div v-if="error" class="notice notice-danger" style="margin-bottom: 12px">{{ error }}</div>
        <button class="submit" :disabled="loading" type="submit">
          <Loader2 v-if="loading" class="spin" />
          <span>{{ loading ? '请稍候…' : isRegister ? '注册并进入' : isChange ? '确认修改' : '登录' }}</span>
          <ArrowRight v-if="!loading" class="arrow" />
        </button>
        <div class="switch">
          <template v-if="isRegister">已有账号？<RouterLink to="/login">去登录</RouterLink></template>
          <template v-else-if="isChange">已有账号？<RouterLink to="/login">去登录</RouterLink></template>
          <template v-else>还没有账号？<RouterLink to="/register">注册</RouterLink></template>
        </div>
      </form>
    </div>
  </div>
</template>

<style scoped>
.auth { display: flex; min-height: 100vh; background: var(--bg); position: relative; }
/* ---------------- 左侧品牌区 ---------------- */
.auth-hero {
  --ink: #0b2a5c; --ink-2: #48638f; --orb-a: #bfdbfe; --orb-b: #a5f3fc; --orb-c: #c7d2fe;
  flex: 1.1; min-width: 0; padding: 40px 56px 36px; display: flex; flex-direction: column; color: var(--ink); position: relative; overflow: hidden;
  background: linear-gradient(155deg, #f7fbff 0%, #eaf3ff 52%, #dfecff 100%);
}
[data-theme="dark"] .auth-hero {
  --ink: #f1f6ff; --ink-2: #a9bddc; --orb-a: #1d4ed8; --orb-b: #0e7490; --orb-c: #4338ca;
  background: linear-gradient(155deg, #0a1730 0%, #0d2147 55%, #0b2f4d 100%);
}
/* 品牌区只用配色里的两种颜色：底色、文字、光斑都由主色（和搭配色）调出来（浏览器不支持 color-mix 时保留上面的默认蓝） */
@supports (color: color-mix(in srgb, red, blue)) {
  .auth-hero {
    --ink: color-mix(in srgb, var(--primary) 30%, #0b1220); --ink-2: color-mix(in srgb, var(--primary) 30%, #5b6474);
    --orb-a: color-mix(in srgb, var(--primary) 30%, #fff); --orb-b: color-mix(in srgb, var(--primary-2) 26%, #fff); --orb-c: color-mix(in srgb, var(--primary) 16%, #fff);
    background: linear-gradient(155deg, color-mix(in srgb, var(--primary) 3%, #fff) 0%, color-mix(in srgb, var(--primary) 9%, #fff) 52%, color-mix(in srgb, var(--primary) 15%, #fff) 100%);
  }
  [data-theme="dark"] .auth-hero {
    --ink: #f3f6fb; --ink-2: color-mix(in srgb, var(--primary) 22%, #aab4c3);
    --orb-a: color-mix(in srgb, var(--primary) 62%, #000); --orb-b: color-mix(in srgb, var(--primary-2) 46%, #000); --orb-c: color-mix(in srgb, var(--primary) 40%, #000);
    background: linear-gradient(155deg, color-mix(in srgb, var(--primary) 9%, #0b0f17) 0%, color-mix(in srgb, var(--primary) 22%, #0b0f17) 55%, color-mix(in srgb, var(--primary) 15%, #0b0f17) 100%);
  }
}
.orb { position: absolute; border-radius: 50%; filter: blur(60px); opacity: .75; pointer-events: none; animation: drift 16s ease-in-out infinite alternate; }
[data-theme="dark"] .orb { opacity: .45; }
.o1 { width: 420px; height: 420px; left: -140px; top: -160px; background: var(--orb-a); }
.o2 { width: 360px; height: 360px; right: -120px; bottom: -120px; background: var(--orb-b); animation-delay: -5s; }
.o3 { width: 240px; height: 240px; right: 18%; top: 22%; background: var(--orb-c); opacity: .5; animation-delay: -9s; }
@keyframes drift { from { transform: translate(0, 0) scale(1); } to { transform: translate(26px, 18px) scale(1.08); } }

.hero-brand { display: flex; align-items: center; gap: 12px; position: relative; }
.hero-logo { width: 48px; height: 48px; display: flex; align-items: center; justify-content: center; flex-shrink: 0; }
.hero-logo img { width: 48px; height: 48px; display: block; object-fit: contain; }
.hero-name { font-size: 18px; font-weight: 700; letter-spacing: -.01em; }
.hero-sub { font-size: 12px; color: var(--ink-2); }

/* 主视觉：透明底 Logo，占满品牌区剩余空间并按比例缩放（宽、高哪边先顶到就按哪边），明暗两套通用 */
.hero-art { position: relative; flex: 1 1 0; min-height: 120px; margin: 14px 0 18px; }
.art-glow {
  position: absolute; inset: 0; margin: auto; width: 100%; height: 100%; max-width: 640px; max-height: 440px; border-radius: 50%; pointer-events: none;
  background: radial-gradient(closest-side, rgba(255, 255, 255, .92), rgba(255, 255, 255, .5) 55%, rgba(255, 255, 255, 0));
}
[data-theme="dark"] .art-glow { background: radial-gradient(closest-side, rgba(var(--primary-rgb), .26), rgba(var(--primary-rgb), .08) 60%, rgba(var(--primary-rgb), 0)); }
.art-img {
  position: absolute; inset: 0; margin: auto; display: block; width: 100%; height: 100%; max-width: 560px; max-height: 388px; object-fit: contain;
  animation: float 6s ease-in-out infinite; filter: drop-shadow(0 18px 26px rgba(var(--primary-rgb), .22));
}
[data-theme="dark"] .art-img { filter: drop-shadow(0 20px 30px rgba(0, 0, 0, .45)); }
@keyframes float { 0%, 100% { transform: translateY(0); } 50% { transform: translateY(-10px); } }

.hero-title { font-size: 28px; line-height: 1.4; font-weight: 700; letter-spacing: -.01em; position: relative; }
.grad { background: linear-gradient(90deg, var(--primary), var(--primary-2)); -webkit-background-clip: text; background-clip: text; color: transparent; }
[data-theme="dark"] .grad { background-image: linear-gradient(90deg, var(--primary-text), var(--primary-2)); }
.hero-feats { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 22px; position: relative; }
.feat {
  display: inline-flex; align-items: center; gap: 7px; height: 34px; padding: 0 13px; border-radius: 999px; cursor: default;
  border: 1px solid rgba(var(--primary-rgb), .18); background: rgba(255, 255, 255, .6); color: var(--ink); font-size: 13px; font-weight: 600;
  backdrop-filter: blur(6px); transition: background .2s, color .2s, border-color .2s, box-shadow .2s;
}
.feat svg { width: 15px; height: 15px; }
.feat.on { background: var(--primary); border-color: var(--primary); color: var(--on-primary); box-shadow: 0 6px 16px rgba(var(--primary-rgb), .3); }
[data-theme="dark"] .feat { background: rgba(255, 255, 255, .07); border-color: rgba(255, 255, 255, .14); }
[data-theme="dark"] .feat.on { background: var(--primary); border-color: var(--primary); }
.feat-desc { margin-top: 12px; min-height: 22px; font-size: 13.5px; color: var(--ink-2); position: relative; }
.swap-enter-active, .swap-leave-active { transition: opacity .22s, transform .22s; }
.swap-enter-from { opacity: 0; transform: translateY(6px); }
.swap-leave-to { opacity: 0; transform: translateY(-6px); }
.hero-foot { margin-top: 26px; display: flex; align-items: center; gap: 10px; font-size: 12px; color: var(--ink-2); position: relative; }
.hero-foot .dot { width: 3px; height: 3px; border-radius: 50%; background: currentColor; opacity: .6; }

/* ---------------- 右侧表单 ---------------- */
.auth-panel { flex: 1; display: flex; align-items: center; justify-content: center; padding: 40px; }
.auth-card { width: 420px; max-width: 100%; }
.card-logo { display: none; width: 64px; height: 64px; margin-bottom: 12px; object-fit: contain; }
.greet { display: inline-flex; align-items: center; gap: 6px; height: 26px; padding: 0 11px 0 9px; border-radius: 999px; background: var(--primary-soft); color: var(--primary-text); font-size: 12.5px; font-weight: 600; }
.greet svg { width: 14px; height: 14px; }
.auth-card h2 { font-size: 24px; font-weight: 700; margin-top: 12px; letter-spacing: -.01em; }
.sub { margin: 6px 0 22px; color: var(--text-3); font-size: 13px; line-height: 1.6; }
.auth-card .input { height: 42px; font-size: 14px; border-radius: 11px; }
.auth-card .input-group > svg { left: 12px; width: 15px; height: 15px; }
.auth-card .input-group > .input { padding-left: 36px; }

.who { display: flex; align-items: center; gap: 12px; padding: 10px 12px; margin-bottom: 14px; border: 1px solid var(--border); border-radius: 13px; background: var(--bg-elev); }
.who-avatar { width: 38px; height: 38px; border-radius: 50%; background: linear-gradient(135deg, var(--primary), var(--primary-hover)); color: var(--on-primary); font-weight: 700; font-size: 15px; display: flex; align-items: center; justify-content: center; flex-shrink: 0; }
.who-main { flex: 1; min-width: 0; }
.who-name { font-weight: 600; font-size: 14px; }
.who-acc { font-size: 12px; color: var(--text-3); font-family: var(--mono); }
.who-switch { border: none; background: transparent; color: var(--primary-text); font-size: 12.5px; cursor: pointer; padding: 6px 8px; border-radius: 8px; flex-shrink: 0; }
.who-switch:hover { background: var(--primary-soft); }

.remember { display: flex; align-items: center; gap: 7px; margin: -2px 0 16px; font-size: 12.5px; color: var(--text-2); cursor: pointer; user-select: none; }
.remember input { width: 14px; height: 14px; accent-color: var(--primary); cursor: pointer; }
.remember em { font-style: normal; color: var(--text-4); margin-left: 2px; }
.meter { display: flex; align-items: center; gap: 4px; height: 16px; }
.meter span { width: 26px; height: 4px; border-radius: 2px; background: var(--border); transition: background .2s; }
.meter em { font-style: normal; font-size: 11.5px; color: var(--text-4); margin-left: 4px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.meter.l1 span:nth-child(1) { background: var(--red); }
.meter.l2 span:nth-child(-n+2) { background: var(--orange); }
.meter.l3 span { background: var(--green); }
.meter.l1 em { color: var(--red-text); }
.meter.l2 em { color: var(--orange-text); }
.meter.l3 em { color: var(--green-text); }
.meter.dup em { color: var(--red-text); }
.label-link { margin-left: auto; border: none; background: transparent; color: var(--primary-text); font-size: 12.5px; font-weight: 500; cursor: pointer; padding: 0; }
.label-link:hover { text-decoration: underline; }
.match { display: flex; align-items: center; gap: 4px; height: 16px; font-size: 11.5px; color: var(--red-text); }
.match.ok { color: var(--green-text); }
.match.placeholder { color: var(--text-4); }
.match svg { width: 12px; height: 12px; }
.caps { display: flex; align-items: center; gap: 6px; margin: -4px 0 12px; font-size: 12px; color: var(--orange-text); }
.caps svg { width: 13px; height: 13px; }

.submit {
  width: 100%; height: 44px; border: none; border-radius: 12px; cursor: pointer; color: var(--on-primary); font-size: 15px; font-weight: 600;
  display: flex; align-items: center; justify-content: center; gap: 8px;
  background: linear-gradient(90deg, var(--primary), var(--primary-2)); box-shadow: 0 8px 20px rgba(var(--primary-rgb), .28);
  transition: transform .15s, box-shadow .15s, filter .15s;
}
.submit:hover:not(:disabled) { transform: translateY(-1px); box-shadow: 0 12px 26px rgba(var(--primary-rgb), .34); }
.submit:active:not(:disabled) { transform: translateY(0); }
.submit:focus-visible { outline: none; box-shadow: var(--ring), 0 8px 20px rgba(var(--primary-rgb), .28); }
.submit:disabled { opacity: .65; cursor: not-allowed; }
.submit svg { width: 16px; height: 16px; }
.submit .arrow { transition: transform .15s; }
.submit:hover:not(:disabled) .arrow { transform: translateX(3px); }
.switch { text-align: center; margin-top: 16px; color: var(--text-3); font-size: 13px; }

@media (max-width: 900px) {
  .auth-hero { display: none; }
  .card-logo { display: block; }
}
@media (max-height: 720px) {
  .auth-hero { padding: 28px 48px 24px; }
  .hero-title { font-size: 24px; }
  .hero-feats { margin-top: 14px; }
  .hero-foot { margin-top: 16px; }
}
@media (prefers-reduced-motion: reduce) {
  .orb, .art-img { animation: none; }
}
</style>
