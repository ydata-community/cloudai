<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  MessagesSquare, FolderOpen, Bot, Users, LayoutGrid, CalendarClock, Radio, FileText, Database, LineChart,
  Wrench, PlugZap, KeyRound, Sparkles, Webhook, SquareTerminal, Cloud, Settings, BookOpen,
  ChevronsUpDown, Check, Plus, LogOut, ScanSearch, Lock, ClipboardCheck, Tags, PanelLeftClose, PanelLeftOpen, IterationCw, Palette,
} from 'lucide-vue-next'
import { useAuth } from '@/stores/auth'
import { navPosition, sidebarCollapsed } from '@/stores/ui'
import Popover from '@/components/ui/Popover.vue'
import BrandLogo from '@/components/ui/BrandLogo.vue'
import Modal from '@/components/ui/Modal.vue'
import UserAvatar from '@/components/ui/UserAvatar.vue'
import AppearanceDrawer from '@/components/layout/AppearanceDrawer.vue'
import ChangePasswordModal from '@/components/auth/ChangePasswordModal.vue'
import { http } from '@/api/http'
import { toast } from '@/components/ui/toast'

const auth = useAuth()
const route = useRoute()
const router = useRouter()

const nav = [
  {
    group: 'Agents',
    items: [
      { to: '/sessions', label: '会话', icon: MessagesSquare, perm: 'agent:view' },
      { to: '/workspace', label: '工作区', icon: FolderOpen, perm: 'sandbox:view' },
      { to: '/agents', label: '智能体', icon: Bot, perm: 'agent:view' },
      { to: '/teams', label: 'Agent小队', icon: Users, perm: 'team:view' },
      { to: '/taskboard', label: '任务看板', icon: LayoutGrid, perm: 'team:view' },
      { to: '/schedules', label: '定时任务', icon: CalendarClock, perm: 'schedule:view' },
      { to: '/channels', label: '消息通道', icon: Radio, perm: 'channel:view' },
      { to: '/files', label: '文件中心', icon: FileText, perm: 'file:view' },
      { to: '/memory', label: '记忆库', icon: Database, perm: 'memory:view' },
      { to: '/vector-search', label: '向量库查询', icon: ScanSearch, perm: 'memory:view' },
      { to: '/usage', label: '用量', icon: LineChart, perm: 'usage:view' },
    ],
  },
  {
    group: '评测',
    items: [
      { to: '/evals', label: 'Agent 评测', icon: ClipboardCheck, perm: 'eval:view' },
      { to: '/annotations', label: '人工打标', icon: Tags, perm: 'eval:view' },
      { to: '/rsi', label: 'RSI 自迭代', icon: IterationCw, perm: 'eval:view' },
    ],
  },
  {
    group: 'Plugins',
    items: [
      { to: '/plugins/tools', label: '工具集成', icon: Wrench, perm: 'plugin:view' },
      { to: '/plugins/mcp', label: 'MCP 服务', icon: PlugZap, perm: 'plugin:view' },
      { to: '/plugins/credentials', label: '凭据', icon: KeyRound, perm: 'plugin:view' },
      { to: '/plugins/skills', label: 'Skills', icon: Sparkles, perm: 'plugin:view' },
      { to: '/plugins/hooks', label: 'Hooks', icon: Webhook, perm: 'plugin:view' },
    ],
  },
  {
    group: '沙箱',
    items: [
      { to: '/sandbox', label: 'Sandbox', icon: SquareTerminal, perm: 'sandbox:view' },
      { to: '/runtime-envs', label: '运行环境', icon: Cloud, perm: 'sandbox:view' },
    ],
  },
]

function isActive(to: string) {
  if (to === '/plugins/tools') return route.path.startsWith('/plugins/tools')
  return route.path === to || route.path.startsWith(to + '/')
}

const denied = computed(() => !!route.meta.perm && auth.ready && !auth.can(route.meta.perm))

// ---------------- 外观 / 导航位置 ----------------
const DOCS_URL = 'https://ydata-community.github.io/cloudai/'
const appearanceOpen = ref(false)
const isTop = computed(() => navPosition.value === 'top')
/** 顶部导航：一级是分组，二级是当前分组下的页面 */
const activeGroup = computed(() => nav.find((g) => g.items.some((it) => isActive(it.to))) || null)
function groupTarget(g: (typeof nav)[number]) {
  // 已经在这个分组里就留在当前页，否则进入第一个有权限的页面
  if (activeGroup.value === g) return route.path
  return (g.items.find((it) => !auth.ready || auth.can(it.perm)) || g.items[0]).to
}

// ---------------- 空间切换 ----------------
const spaceOpen = ref(false)
const spaceBtn = ref<HTMLElement | null>(null)
const userOpen = ref(false)
const userBtn = ref<HTMLElement | null>(null)
const createOpen = ref(false)
const pwdOpen = ref(false)
const newSpace = ref({ name: '', description: '' })
const viewKey = ref(0)

async function switchSpace(id: string) {
  spaceOpen.value = false
  if (id === auth.spaceId) return
  await auth.switchSpace(id)
  viewKey.value++
  // 详情页切空间后回到列表
  const top = '/' + (route.path.split('/')[1] || 'sessions')
  if (route.params.id) router.push(top)
}

async function createSpace() {
  if (!newSpace.value.name.trim()) return toast.warning('请输入空间名称')
  const s = await http.post<{ id: string }>('/spaces', newSpace.value)
  await auth.loadSpaces()
  createOpen.value = false
  newSpace.value = { name: '', description: '' }
  await switchSpace(s.id)
  toast.success('空间已创建')
}

function logout() {
  auth.logout()
  router.replace('/login')
}

onMounted(async () => {
  if (!auth.ready) {
    try {
      await auth.bootstrap()
    } catch {
      /* 401 已处理 */
    }
  }
})

watch(() => auth.spaceId, () => auth.loadSpaces())
</script>

<template>
  <div class="shell" :class="{ collapsed: sidebarCollapsed && !isTop, top: isTop, 'has-sub': isTop && !!activeGroup }">
    <header v-if="isTop" class="topnav">
      <div class="tn-main">
        <RouterLink to="/" class="tn-brand" title="CloudAI">
          <BrandLogo tone="nav" />
          <span>CloudAI</span>
        </RouterLink>
        <nav class="tn-groups" aria-label="主导航">
          <RouterLink v-for="g in nav" :key="g.group" :to="groupTarget(g)" class="tn-group" :class="{ active: activeGroup === g }">{{ g.group }}</RouterLink>
          <RouterLink to="/settings/basic" class="tn-group" :class="{ active: route.path.startsWith('/settings') }">空间配置</RouterLink>
        </nav>
        <div class="spacer" />
        <button ref="spaceBtn" class="space-switch tn-space" :title="`空间：${auth.space?.name || '选择空间'}`" @click="spaceOpen = !spaceOpen">
          <span class="space-badge">{{ (auth.space?.name || '空').slice(0, 1) }}</span>
          <span class="ellipsis" style="flex: 1; text-align: left">{{ auth.space?.name || '选择空间' }}</span>
          <ChevronsUpDown class="ss-arrow" />
        </button>
        <span class="v-divider" />
        <a class="icon-btn" :href="DOCS_URL" target="_blank" rel="noopener noreferrer" title="使用文档" aria-label="使用文档"><BookOpen /></a>
        <button class="icon-btn" title="主题设置" aria-label="主题设置" @click="appearanceOpen = true"><Palette /></button>
        <button ref="userBtn" class="tn-user" :title="auth.user?.displayName" @click="userOpen = !userOpen">
          <UserAvatar :name="auth.user?.displayName" :avatar="auth.user?.avatar" :size="26" themed />
        </button>
      </div>
      <nav v-if="activeGroup" class="tn-sub" :aria-label="activeGroup.group">
        <RouterLink
          v-for="it in activeGroup.items" :key="it.to" :to="it.to" class="tn-item"
          :class="{ active: isActive(it.to), dim: auth.ready && !auth.can(it.perm) }"
        >
          <component :is="it.icon" class="nav-ico" />
          <span>{{ it.label }}</span>
        </RouterLink>
      </nav>
    </header>

    <aside v-else class="sidebar">
      <div class="brand">
        <div class="brand-logo"><BrandLogo tone="nav" alt="CloudAI" /></div>
        <div class="brand-text">
          <div class="brand-name">CloudAI</div>
          <div class="brand-sub">云原生智能体</div>
        </div>
        <button class="icon-btn sm brand-toggle" title="收起菜单" aria-label="收起菜单" @click="sidebarCollapsed = true"><PanelLeftClose /></button>
      </div>
      <button v-if="sidebarCollapsed" class="icon-btn rail-toggle" title="展开菜单" aria-label="展开菜单" @click="sidebarCollapsed = false"><PanelLeftOpen /></button>

      <button ref="spaceBtn" class="space-switch" :title="sidebarCollapsed ? `空间：${auth.space?.name || '选择空间'}` : undefined" @click="spaceOpen = !spaceOpen">
        <span class="space-badge">{{ (auth.space?.name || '空').slice(0, 1) }}</span>
        <span class="ellipsis" style="flex: 1; text-align: left">{{ auth.space?.name || '选择空间' }}</span>
        <ChevronsUpDown class="ss-arrow" />
      </button>

      <nav class="nav">
        <div v-for="g in nav" :key="g.group" class="nav-group">
          <div class="nav-label">{{ g.group }}</div>
          <RouterLink
            v-for="it in g.items"
            :key="it.to"
            :to="it.to"
            class="nav-item"
            :class="{ active: isActive(it.to), dim: auth.ready && !auth.can(it.perm) }"
            :title="sidebarCollapsed ? it.label : undefined"
          >
            <component :is="it.icon" class="nav-ico" />
            <span>{{ it.label }}</span>
          </RouterLink>
        </div>
      </nav>

      <div class="side-foot">
        <RouterLink to="/settings/basic" class="nav-item" :class="{ active: route.path.startsWith('/settings') }" :title="sidebarCollapsed ? '空间配置' : undefined">
          <Settings class="nav-ico" /><span>空间配置</span>
        </RouterLink>
        <button ref="userBtn" class="user-row" :title="sidebarCollapsed ? auth.user?.displayName : undefined" @click="userOpen = !userOpen">
          <UserAvatar :name="auth.user?.displayName" :avatar="auth.user?.avatar" :size="24" themed />
          <span class="ellipsis" style="flex: 1; text-align: left">{{ auth.user?.displayName }}</span>
          <ChevronsUpDown class="ss-arrow" />
        </button>
      </div>
    </aside>

    <!-- 空间切换 / 用户菜单：侧边与顶部导航共用 -->
    <Popover :open="spaceOpen" :anchor="spaceBtn" :match-width="!isTop && !sidebarCollapsed" :align="isTop ? 'end' : 'start'" :min-width="220" @close="spaceOpen = false">
      <div class="pop-label">切换空间</div>
      <div v-for="s in auth.spaces" :key="s.id" class="pop-item" @click="switchSpace(s.id)">
        <span class="space-badge">{{ s.name.slice(0, 1) }}</span>
        <span class="ellipsis" style="flex: 1">{{ s.name }}</span>
        <span class="tiny faint">{{ s.memberCount }} 人</span>
        <Check v-if="s.id === auth.spaceId" class="pop-check" />
      </div>
      <div class="pop-divider" />
      <div class="pop-item" @click="spaceOpen = false; createOpen = true"><Plus class="pop-ico" /> 新建空间</div>
    </Popover>
    <Popover :open="userOpen" :anchor="userBtn" :align="isTop ? 'end' : 'start'" :min-width="210" @close="userOpen = false">
      <div class="user-card">
        <UserAvatar :name="auth.user?.displayName" :avatar="auth.user?.avatar" :size="32" show-name :sub="auth.user?.email" themed />
      </div>
      <div class="pop-divider" />
      <div class="pop-item" @click="userOpen = false; appearanceOpen = true"><Palette class="pop-ico" /> 主题设置</div>
      <div class="pop-item" @click="userOpen = false; pwdOpen = true"><KeyRound class="pop-ico" /> 修改密码</div>
      <div class="pop-item danger" @click="logout"><LogOut class="pop-ico" /> 退出登录</div>
    </Popover>

    <main class="main">
      <header v-if="!isTop" class="topbar">
        <button class="icon-btn" :title="sidebarCollapsed ? '展开菜单' : '收起菜单'" @click="sidebarCollapsed = !sidebarCollapsed"><PanelLeftOpen v-if="sidebarCollapsed" /><PanelLeftClose v-else /></button>
        <span class="v-divider" />
        <span class="crumb" :class="{ cur: !route.meta.title }">{{ auth.space?.name }}</span>
        <template v-if="route.meta.title"><span class="crumb-sep">/</span><span class="crumb cur">{{ route.meta.title }}</span></template>
        <div class="spacer" />
        <a class="icon-btn" :href="DOCS_URL" target="_blank" rel="noopener noreferrer" title="使用文档" aria-label="使用文档"><BookOpen /></a>
        <button class="icon-btn" title="主题设置" aria-label="主题设置" @click="appearanceOpen = true"><Palette /></button>
      </header>
      <section class="content">
        <div v-if="!auth.ready" class="boot"><div class="skeleton" style="width: 220px; height: 14px" /></div>
        <div v-else-if="!auth.spaceId" class="boot">请先创建或加入一个空间</div>
        <div v-else-if="denied" class="boot">
          <div class="empty">
            <div class="empty-icon"><Lock /></div>
            <div class="empty-title">没有访问权限</div>
            <div class="small">当前角色没有「{{ route.meta.title }}」的访问权限，请联系空间管理员</div>
          </div>
        </div>
        <RouterView v-else :key="viewKey + ':' + auth.spaceId" />
      </section>
    </main>

    <Modal :open="createOpen" title="新建空间" subtitle="空间之间相互隔离，空间内的 Agent 不能调用其他空间的 Agent。" width="440px" @close="createOpen = false">
      <div class="field"><label>空间名称 <span class="req">*</span></label><input v-model="newSpace.name" class="input" placeholder="例如：风控数据" maxlength="64" /></div>
      <div class="field"><label>描述</label><textarea v-model="newSpace.description" class="textarea" placeholder="可选" /></div>
      <template #footer>
        <button class="btn" @click="createOpen = false">取消</button>
        <button class="btn btn-primary" @click="createSpace">创建</button>
      </template>
    </Modal>
    <AppearanceDrawer :open="appearanceOpen" @close="appearanceOpen = false" />
    <ChangePasswordModal :open="pwdOpen" @close="pwdOpen = false" />
  </div>
</template>

<style scoped>
.shell { display: flex; height: 100vh; overflow: hidden; }
/* 顶部导航：整体改为上下结构 */
.shell.top { flex-direction: column; --topbar-h: 50px; }
.shell.top.has-sub { --topbar-h: 92px; }
.topnav { flex-shrink: 0; background: var(--nav-bg); color: var(--nav-text); }
.tn-main .v-divider { background: var(--nav-divider); }
.tn-main { height: 50px; display: flex; align-items: center; gap: 8px; padding: 0 14px 0 12px; border-bottom: 1px solid var(--nav-border); }
.tn-brand { display: flex; align-items: center; gap: 8px; margin-right: 10px; color: var(--nav-text-strong); font-weight: 700; font-size: 15px; letter-spacing: -.01em; text-decoration: none !important; flex-shrink: 0; }
.tn-brand img { width: 34px; height: 34px; display: block; object-fit: contain; }
.tn-groups { height: 100%; display: flex; align-items: stretch; gap: 2px; min-width: 0; overflow-x: auto; scrollbar-width: none; }
.tn-groups::-webkit-scrollbar { display: none; }
.tn-group {
  position: relative; padding: 0 12px; display: inline-flex; align-items: center; white-space: nowrap; flex-shrink: 0; z-index: 0;
  color: var(--nav-text); font-size: 13.5px; font-weight: 500; text-decoration: none !important; transition: color .12s;
}
.tn-group::before { content: ''; position: absolute; inset: 9px 0; border-radius: 8px; z-index: -1; transition: background .12s; }
.tn-group:hover { color: var(--nav-text-strong); }
.tn-group:hover::before { background: var(--nav-hover); }
.tn-group.active { color: var(--nav-top-active); font-weight: 650; }
.tn-group.active::after { content: ''; position: absolute; left: 12px; right: 12px; bottom: 0; height: 3px; border-radius: 3px 3px 0 0; background: var(--nav-accent); }
.tn-space { margin-top: 0; max-width: 200px; min-width: 132px; }
.tn-user { width: 32px; height: 32px; padding: 0; border: none; border-radius: 50%; background: transparent; cursor: pointer; display: flex; align-items: center; justify-content: center; flex-shrink: 0; transition: box-shadow .15s; }
.tn-user:hover, .tn-user:focus-visible { outline: none; box-shadow: 0 0 0 3px var(--nav-hover); }
.tn-sub { height: 42px; display: flex; align-items: center; gap: 2px; padding: 0 12px; border-bottom: 1px solid var(--border); background: var(--bg); color: var(--text); overflow-x: auto; scrollbar-width: none; }
.tn-sub::-webkit-scrollbar { display: none; }
.tn-item {
  height: 30px; padding: 0 10px; display: inline-flex; align-items: center; gap: 7px; border-radius: 8px; white-space: nowrap; flex-shrink: 0;
  color: var(--text-2); font-size: 13px; text-decoration: none !important; transition: background .12s, color .12s;
}
.tn-item:hover { background: var(--bg-hover); color: var(--text); }
.tn-item.active { background: var(--bg-active); color: var(--primary-text); font-weight: 600; }
.tn-item.dim { opacity: .5; }
@media (max-width: 860px) {
  .tn-brand span, .tn-space > .ellipsis, .tn-space > .ss-arrow { display: none; }
  .tn-space { min-width: 0; padding: 0 7px; }
}
.sidebar {
  width: var(--sidebar-w); flex-shrink: 0; background: var(--nav-bg); border-right: 1px solid var(--nav-border); color: var(--nav-text);
  display: flex; flex-direction: column; padding: 8px 8px 8px; transition: width .2s ease; overflow: hidden;
}
/* 收起：保留图标栏 */
.collapsed .sidebar { width: var(--sidebar-rail-w); }
.brand {
  display: flex; align-items: center; gap: 9px; padding: 8px 10px 8px 8px; border-radius: 12px;
  background: var(--nav-brand-bg); border: 1px solid var(--nav-brand-border);
}
/* 浅色导航：品牌底色是主色的浅渐变；主色铺底时用上面的半透明变量 */
@supports (color: color-mix(in srgb, red, blue)) {
  html:not([data-nav="fill"]) .brand {
    background: linear-gradient(135deg, color-mix(in srgb, var(--primary) 11%, var(--bg-elev)), color-mix(in srgb, var(--primary) 4%, var(--bg-elev)));
    border-color: color-mix(in srgb, var(--primary) 20%, var(--border));
  }
}
/* Logo 是透明底的，不再垫白色方块，深色下也不会出现白框 */
.brand-logo { width: 36px; height: 36px; display: flex; align-items: center; justify-content: center; flex-shrink: 0; }
.brand-logo img { width: 36px; height: 36px; display: block; object-fit: contain; }
.brand-text { flex: 1; min-width: 0; white-space: nowrap; }
.brand-name { font-weight: 700; font-size: 14px; letter-spacing: -.01em; color: var(--nav-text-strong); }
.brand-sub { font-size: 11px; color: var(--nav-text-dim); }
/* 导航里的图标按钮跟随导航配色 */
.sidebar .icon-btn, .tn-main .icon-btn { color: var(--nav-text-dim); }
.sidebar .icon-btn:hover, .tn-main .icon-btn:hover { background: var(--nav-hover); color: var(--nav-text-strong); }
.brand-toggle { opacity: .55; }
.brand:hover .brand-toggle, .brand-toggle:focus-visible { opacity: 1; }
.rail-toggle { margin: 6px auto 0; width: 34px; height: 30px; }
.collapsed .brand { padding: 2px; justify-content: center; background: transparent; border-color: transparent; }
.collapsed .brand-text, .collapsed .brand-toggle { display: none; }
.space-switch {
  margin-top: 8px; display: flex; align-items: center; gap: 8px; height: 32px; padding: 0 8px; border-radius: 9px;
  border: 1px solid var(--nav-elev-border); background: var(--nav-elev); color: var(--nav-text-strong); cursor: pointer; font-size: 13px; font-weight: 500;
}
.space-switch:hover { background: var(--nav-hover); }
html:not([data-nav="fill"]) .space-switch:hover { background: var(--nav-elev); border-color: var(--border-strong); }
.space-switch .space-badge { background: var(--nav-badge-bg); color: var(--nav-badge-text); }
.space-switch { white-space: nowrap; flex-shrink: 0; }
.collapsed .space-switch { justify-content: center; padding: 0; margin-top: 6px; }
.collapsed .space-switch > .ellipsis, .collapsed .space-switch > .ss-arrow { display: none; }
.space-badge { width: 18px; height: 18px; border-radius: 5px; background: var(--primary-soft-2); color: var(--primary-text); font-size: 10.5px; font-weight: 700; display: inline-flex; align-items: center; justify-content: center; flex-shrink: 0; }
.ss-arrow { width: 13px; height: 13px; color: var(--nav-text-dim); flex-shrink: 0; }
.nav { flex: 1; overflow-y: auto; margin-top: 8px; padding-right: 2px; }
.nav-group { margin-bottom: 8px; }
.nav-label { font-size: 11.5px; color: var(--nav-text-dim); padding: 10px 8px 4px; }
.nav::-webkit-scrollbar-thumb { background-color: var(--nav-scroll); }
.nav-item {
  display: flex; align-items: center; gap: 9px; height: 30px; padding: 0 9px; border-radius: 8px;
  color: var(--nav-text); font-size: 13px; text-decoration: none !important; transition: background .12s, color .12s; margin: 1px 0;
}
.nav-item:hover { background: var(--nav-hover); color: var(--nav-text-strong); }
.nav-item.active, .nav-item.active:hover { background: var(--nav-active-bg); color: var(--nav-active-text); font-weight: 600; }
.nav-item.dim { opacity: .5; }
.nav-item, .nav-label { white-space: nowrap; }
.collapsed .nav { padding-right: 0; scrollbar-width: none; }
.collapsed .nav::-webkit-scrollbar { display: none; }
.collapsed .nav-label { height: 1px; padding: 0; margin: 8px 8px; background: var(--nav-divider); font-size: 0; overflow: hidden; }
.collapsed .nav-group:first-child .nav-label { display: none; }
.collapsed .nav-item { justify-content: center; padding: 0; height: 34px; }
.collapsed .nav-item > span { display: none; }
.collapsed .nav-ico { width: 17px; height: 17px; }
.collapsed .user-row { justify-content: center; padding: 0; }
.collapsed .user-row > .ellipsis, .collapsed .user-row > .ss-arrow { display: none; }
.nav-ico { width: 15px; height: 15px; flex-shrink: 0; }
.side-foot { border-top: 1px solid var(--nav-divider); padding-top: 6px; display: flex; flex-direction: column; gap: 2px; }
.user-row { display: flex; align-items: center; gap: 8px; height: 36px; padding: 0 8px; border-radius: 8px; border: none; background: transparent; color: var(--nav-text-strong); cursor: pointer; font-size: 13px; font-weight: 500; }
.user-row:hover { background: var(--nav-hover); }
/* 导航里「我」的头像：浅色导航是主色，主色铺底时换成搭配色 */
.user-row :deep(.ua-img.themed), .tn-user :deep(.ua-img.themed) { background: var(--nav-avatar-bg); color: var(--nav-avatar-text); }
.user-card { padding: 8px 8px 6px; }
.pop-label { font-size: 11.5px; color: var(--text-3); padding: 6px 8px 4px; }
.pop-item { display: flex; align-items: center; gap: 8px; padding: 7px 8px; border-radius: 8px; cursor: pointer; font-size: 13px; }
.pop-item:hover { background: var(--bg-hover); }
.pop-item.danger { color: var(--red-text); }
.pop-ico { width: 15px; height: 15px; color: var(--text-3); }
.pop-item.danger .pop-ico { color: var(--red-text); }
.pop-check { width: 14px; height: 14px; color: var(--primary); }
.pop-divider { height: 1px; background: var(--divider); margin: 4px 2px; }

.main { flex: 1; min-width: 0; min-height: 0; display: flex; flex-direction: column; }
.topbar { height: var(--topbar-h); flex-shrink: 0; display: flex; align-items: center; gap: 10px; padding: 0 12px; border-bottom: 1px solid var(--border); background: var(--bg); }
.crumb { font-size: 13px; color: var(--text-3); font-weight: 500; min-width: 0; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.crumb.cur { color: var(--text); font-weight: 600; }
.crumb-sep { color: var(--text-4); font-size: 13px; }
.content { flex: 1; min-height: 0; overflow: auto; position: relative; }
.boot { height: 100%; display: flex; align-items: center; justify-content: center; color: var(--text-3); }
</style>
