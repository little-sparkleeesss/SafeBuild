<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch, type Component } from 'vue'
import { RouterLink, RouterView, useRoute, useRouter } from 'vue-router'
import {
  BellRing,
  Boxes,
  Cctv,
  ChevronRight,
  Cpu,
  LayoutDashboard,
  LoaderCircle,
  LogOut,
  MapPin,
  MapPinned,
  RefreshCw,
  Shield,
  ShieldCheck,
  Wifi,
  WifiOff,
} from 'lucide-vue-next'
import { authState, clearAuth } from '@/composables/useAuth'
import {
  connectMonitorSocket,
  disconnectMonitorSocket,
  monitorState,
} from '@/composables/useMonitorSocket'
import { requestResync } from '@/composables/useSync'
import { toast } from '@/composables/useToast'
import { formatClock, ROLE_LABELS } from '@/utils/format'

interface NavItem {
  to: string
  label: string
  icon: Component
}

const navItems: NavItem[] = [
  { to: '/dashboard', label: '监控看板', icon: LayoutDashboard },
  { to: '/alarms', label: '报警中心', icon: BellRing },
  { to: '/scene', label: '三维现场', icon: Boxes },
  { to: '/video', label: '视频监控', icon: Cctv },
  { to: '/devices', label: '设备管理', icon: Cpu },
  { to: '/points', label: '监测点管理', icon: MapPinned },
]

const route = useRoute()
const router = useRouter()
const syncing = ref(false)
let syncTimer: ReturnType<typeof setTimeout> | null = null

const pageTitle = computed(() => (typeof route.meta.title === 'string' ? route.meta.title : '监控看板'))

const user = computed(() => authState.user)
const isAdminUser = computed(() => authState.user?.role === 'ADMIN')
const roleLabel = computed(() => (user.value ? ROLE_LABELS[user.value.role] : ''))
const userInitial = computed(() => (user.value?.username ?? 'U').slice(0, 1).toUpperCase())

interface ConnectionView {
  tone: 'online' | 'warning' | 'offline' | 'neutral'
  label: string
  title: string
  icon: Component
  spinning: boolean
}

const connection = computed<ConnectionView>(() => {
  const state = monitorState
  if (!state.browserOnline) {
    return {
      tone: 'offline',
      label: '网络离线',
      title: '浏览器当前处于离线状态，实时推送与数据刷新已暂停',
      icon: WifiOff,
      spinning: false,
    }
  }
  switch (state.status) {
    case 'connected':
      return {
        tone: 'online',
        label: '实时在线',
        title: state.lastMessageAt
          ? `实时通道已连接，最近推送 ${formatClock(state.lastMessageAt)}`
          : '实时通道已连接',
        icon: Wifi,
        spinning: false,
      }
    case 'connecting':
      return {
        tone: 'warning',
        label: '连接中',
        title: '正在连接实时监控通道…',
        icon: LoaderCircle,
        spinning: true,
      }
    case 'reconnecting':
      return {
        tone: 'warning',
        label: state.attempts > 0 ? `重连中 ${state.attempts}` : '重连中',
        title: `${state.lastError || '实时连接已断开'}，系统将自动重试`,
        icon: LoaderCircle,
        spinning: true,
      }
    case 'auth_failed':
      return {
        tone: 'offline',
        label: '实时鉴权失败',
        title: state.lastError || '实时连接鉴权失败，请退出后重新登录',
        icon: WifiOff,
        spinning: false,
      }
    case 'disconnected':
      return {
        tone: 'offline',
        label: '实时离线',
        title: state.lastError || '实时连接已断开',
        icon: WifiOff,
        spinning: false,
      }
    default:
      return {
        tone: 'neutral',
        label: '实时未连接',
        title: '实时监控通道尚未建立',
        icon: WifiOff,
        spinning: false,
      }
  }
})

const updatedLabel = computed(() => {
  const ts = monitorState.lastMessageAt ?? monitorState.lastAuthAt
  return ts ? `更新于 ${formatClock(ts)}` : '等待实时数据'
})

function startSocket() {
  if (authState.token) {
    connectMonitorSocket(authState.token)
  }
}

watch(
  () => authState.token,
  (token) => {
    if (token) {
      connectMonitorSocket(token)
    } else {
      disconnectMonitorSocket()
    }
  },
)

onMounted(startSocket)

onBeforeUnmount(() => {
  if (syncTimer) {
    clearTimeout(syncTimer)
    syncTimer = null
  }
  disconnectMonitorSocket()
})

function handleSync() {
  if (syncing.value) return
  syncing.value = true
  requestResync()
  if (syncTimer) clearTimeout(syncTimer)
  syncTimer = setTimeout(() => {
    syncing.value = false
    syncTimer = null
  }, 850)
}

function handleLogout() {
  clearAuth()
  disconnectMonitorSocket()
  toast.info('已安全退出登录')
  void router.push({ name: 'login' })
}
</script>

<template>
  <div class="shell">
    <aside class="sidebar" aria-label="主导航">
      <div class="brand">
        <span class="brand-mark" aria-hidden="true">
          <svg viewBox="0 0 40 40" role="presentation">
            <rect x="1" y="1" width="38" height="38" rx="11" fill="#10233a" stroke="rgba(246,167,35,.5)" />
            <path d="M10.5 28.5V15.2L20 9l9.5 6.2v13.3" fill="none" stroke="#f6a723" stroke-width="2.3" stroke-linejoin="round" />
            <path d="M15 28.5v-7.2h10v7.2" fill="none" stroke="#2dd4bf" stroke-width="2.1" stroke-linejoin="round" />
            <circle cx="20" cy="16.8" r="2.1" fill="#ffbe45" />
            <path d="M8 32.2h24" stroke="rgba(246,167,35,.5)" stroke-width="2" stroke-linecap="round" />
          </svg>
        </span>
        <span class="brand-copy">
          <strong>筑安智控</strong>
          <small>建筑安全智能监控平台</small>
        </span>
      </div>

      <nav class="nav" aria-label="功能导航">
        <RouterLink
          v-for="item in navItems"
          :key="item.to"
          :to="item.to"
          class="nav-item"
          active-class="is-active"
          :title="item.label"
        >
          <component :is="item.icon" :size="18" :stroke-width="1.9" aria-hidden="true" />
          <span class="nav-label">{{ item.label }}</span>
        </RouterLink>
      </nav>

      <div class="sidebar-foot">
        <div class="site-card">
          <span class="site-icon" aria-hidden="true">
            <MapPin :size="16" />
          </span>
          <div class="site-copy">
            <p class="site-name">示范工地</p>
            <p class="site-meta">单工地 · 实时监测</p>
          </div>
        </div>
      </div>
    </aside>

    <div class="shell-main">
      <header class="topbar">
        <div class="topbar-left">
          <span class="crumb-root">示范工地</span>
          <ChevronRight :size="14" class="crumb-sep" aria-hidden="true" />
          <span class="crumb-current">{{ pageTitle }}</span>
        </div>

        <div class="topbar-right">
          <span class="conn-pill" :class="`conn-pill--${connection.tone}`" :title="connection.title" role="status">
            <component
              :is="connection.icon"
              :size="14"
              :class="{ spin: connection.spinning }"
              :stroke-width="2"
              aria-hidden="true"
            />
            <span class="conn-label">{{ connection.label }}</span>
          </span>

          <span class="updated-label" :title="updatedLabel">{{ updatedLabel }}</span>

          <button
            type="button"
            class="sync-btn"
            :class="{ 'is-busy': syncing }"
            :disabled="syncing"
            title="重新拉取当前页面数据"
            @click="handleSync"
          >
            <RefreshCw :size="15" :class="{ spin: syncing }" aria-hidden="true" />
            <span class="sync-label">{{ syncing ? '同步中' : '同步' }}</span>
          </button>

          <span class="topbar-divider" aria-hidden="true" />

          <div v-if="user" class="user-chip" :title="`${user.username} · ${roleLabel}`">
            <span class="avatar" aria-hidden="true">{{ userInitial }}</span>
            <span class="user-copy">
              <span class="user-name">{{ user.username }}</span>
              <span class="role-tag" :class="{ 'role-tag--admin': isAdminUser }">
                <component :is="isAdminUser ? Shield : ShieldCheck" :size="11" aria-hidden="true" />
                {{ roleLabel }}
              </span>
            </span>
          </div>

          <button type="button" class="logout-btn" aria-label="退出登录" title="退出登录" @click="handleLogout">
            <LogOut :size="16" aria-hidden="true" />
            <span class="logout-label">退出</span>
          </button>
        </div>
      </header>

      <main class="page-content">
        <RouterView />
      </main>
    </div>
  </div>
</template>

<style scoped>
.shell {
  display: grid;
  grid-template-columns: var(--sidebar-w) minmax(0, 1fr);
  min-height: 100vh;
}

/* ---------- Sidebar ---------- */
.sidebar {
  position: sticky;
  top: 0;
  z-index: var(--z-sidebar);
  display: flex;
  flex-direction: column;
  width: 100%;
  height: 100vh;
  padding: 20px 14px 16px;
  background:
    radial-gradient(260px 200px at 0% 0%, rgba(246, 167, 35, 0.07), transparent 70%),
    var(--bg-deep);
  border-right: 1px solid var(--border-subtle);
}

.sidebar::after {
  content: "";
  position: absolute;
  top: 0;
  right: -1px;
  width: 1px;
  height: 150px;
  background: linear-gradient(180deg, var(--amber), transparent);
  opacity: 0.65;
}

.brand {
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 2px 8px 22px;
}

.brand-mark {
  width: 38px;
  height: 38px;
  flex: none;
}

.brand-mark svg {
  width: 100%;
  height: 100%;
}

.brand-copy {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.brand-copy strong {
  color: var(--text-primary);
  font-size: 17px;
  font-weight: 700;
  letter-spacing: 0.02em;
  line-height: 1.25;
}

.brand-copy small {
  margin-top: 2px;
  color: var(--text-muted);
  font-size: 10.5px;
  letter-spacing: 0.04em;
  white-space: nowrap;
}

.nav {
  display: flex;
  flex-direction: column;
  gap: 4px;
  flex: 1;
  min-height: 0;
  overflow-y: auto;
}

.nav-item {
  position: relative;
  display: flex;
  align-items: center;
  gap: 11px;
  min-height: 42px;
  padding: 0 12px;
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  color: var(--text-secondary);
  font-size: 13.5px;
  font-weight: 500;
  transition:
    background-color var(--speed-fast) ease,
    color var(--speed-fast) ease,
    border-color var(--speed-fast) ease;
}

.nav-item svg {
  flex: none;
  color: var(--text-muted);
  transition: color var(--speed-fast) ease;
}

.nav-item:hover {
  background: rgba(143, 173, 205, 0.07);
  color: var(--text-primary);
}

.nav-item:hover svg {
  color: var(--text-secondary);
}

.nav-item.is-active {
  background: linear-gradient(90deg, rgba(246, 167, 35, 0.14), rgba(246, 167, 35, 0.04));
  border-color: rgba(246, 167, 35, 0.24);
  color: var(--text-primary);
  font-weight: 600;
}

.nav-item.is-active::before {
  content: "";
  position: absolute;
  left: -1px;
  top: 9px;
  bottom: 9px;
  width: 3px;
  border-radius: 0 3px 3px 0;
  background: var(--amber);
}

.nav-item.is-active svg {
  color: var(--amber);
}

.sidebar-foot {
  padding-top: 14px;
  margin-top: 12px;
  border-top: 1px solid var(--border-subtle);
}

.site-card {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: rgba(14, 28, 46, 0.65);
}

.site-icon {
  display: grid;
  place-items: center;
  width: 30px;
  height: 30px;
  flex: none;
  border-radius: 8px;
  background: var(--amber-soft);
  color: var(--amber-text);
  border: 1px solid var(--amber-border);
}

.site-name {
  color: var(--text-primary);
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.35;
}

.site-meta {
  margin-top: 1px;
  color: var(--text-muted);
  font-size: 11px;
  line-height: 1.35;
}

/* ---------- Main ---------- */
.shell-main {
  min-width: 0;
  min-height: 100vh;
  background-color: var(--bg-canvas);
  background-image:
    radial-gradient(1100px 520px at 88% -8%, rgba(45, 212, 191, 0.055), transparent 62%),
    radial-gradient(820px 440px at 6% 0%, rgba(246, 167, 35, 0.04), transparent 58%),
    linear-gradient(rgba(143, 173, 205, 0.026) 1px, transparent 1px),
    linear-gradient(90deg, rgba(143, 173, 205, 0.026) 1px, transparent 1px);
  background-size: auto, auto, 46px 46px, 46px 46px;
}

.topbar {
  position: sticky;
  top: 0;
  z-index: var(--z-topbar);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  height: var(--topbar-h);
  padding: 0 var(--page-pad-x);
  background: rgba(8, 18, 32, 0.88);
  border-bottom: 1px solid var(--border-subtle);
  backdrop-filter: blur(12px);
}

.topbar-left {
  display: flex;
  align-items: center;
  gap: 7px;
  min-width: 0;
  font-size: 13px;
}

.crumb-root {
  color: var(--text-muted);
  white-space: nowrap;
}

.crumb-sep {
  color: var(--text-faint);
  flex: none;
}

.crumb-current {
  color: var(--text-primary);
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.topbar-right {
  display: flex;
  align-items: center;
  gap: 9px;
  min-width: 0;
}

.conn-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 29px;
  padding: 0 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-pill);
  background: rgba(143, 173, 205, 0.06);
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 550;
  white-space: nowrap;
  cursor: default;
}

.conn-pill--online {
  color: var(--green-text);
  background: var(--green-soft);
  border-color: var(--green-border);
}

.conn-pill--warning {
  color: var(--amber-text);
  background: var(--amber-soft);
  border-color: var(--amber-border);
}

.conn-pill--offline {
  color: var(--red-text);
  background: var(--red-soft);
  border-color: var(--red-border);
}

.updated-label {
  color: var(--text-muted);
  font-size: 11.5px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.sync-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-height: 32px;
  padding: 0 9px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: rgba(143, 173, 205, 0.05);
  color: var(--text-secondary);
  font-size: 12.5px;
  font-weight: 500;
  white-space: nowrap;
  transition:
    background-color var(--speed-fast) ease,
    border-color var(--speed-fast) ease,
    color var(--speed-fast) ease;
}

.sync-btn:hover:not(:disabled) {
  background: rgba(143, 173, 205, 0.11);
  border-color: var(--border-default);
  color: var(--text-primary);
}

.sync-btn:disabled {
  opacity: 0.7;
}

.topbar-divider {
  width: 1px;
  height: 22px;
  background: var(--border-subtle);
  flex: none;
}

.user-chip {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.avatar {
  display: grid;
  place-items: center;
  width: 31px;
  height: 31px;
  flex: none;
  border-radius: 9px;
  background: linear-gradient(145deg, #1c3a5b, #12273f);
  border: 1px solid var(--border-default);
  color: var(--amber-text);
  font-size: 13px;
  font-weight: 650;
}

.user-copy {
  display: flex;
  flex-direction: column;
  min-width: 0;
  line-height: 1.25;
}

.user-name {
  max-width: 120px;
  color: var(--text-primary);
  font-size: 12.5px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.role-tag {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  color: var(--teal-text);
  font-size: 10.5px;
  font-weight: 500;
  white-space: nowrap;
}

.role-tag--admin {
  color: var(--amber-text);
}

.logout-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-height: 32px;
  padding: 0 9px;
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--text-muted);
  font-size: 12.5px;
  white-space: nowrap;
  transition:
    background-color var(--speed-fast) ease,
    color var(--speed-fast) ease;
}

.logout-btn:hover {
  background: rgba(255, 95, 84, 0.12);
  color: var(--red-text);
}

.page-content {
  width: 100%;
  max-width: 1600px;
  margin: 0 auto;
  padding: var(--page-pad-y) var(--page-pad-x) 40px;
}

/* ---------- Responsive ---------- */
@media (max-width: 1320px) {
  .updated-label {
    display: none;
  }
}

@media (max-width: 1180px) {
  .shell {
    grid-template-columns: var(--sidebar-w-compact) minmax(0, 1fr);
  }

  .sidebar {
    padding: 18px 10px 14px;
    align-items: center;
  }

  .brand {
    padding: 0 0 18px;
    justify-content: center;
  }

  .brand-copy {
    display: none;
  }

  .nav {
    width: 100%;
    align-items: center;
  }

  .nav-item {
    width: 48px;
    height: 44px;
    min-height: 44px;
    padding: 0;
    justify-content: center;
  }

  .nav-label {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip: rect(0, 0, 0, 0);
    white-space: nowrap;
  }

  .nav-item.is-active::before {
    left: -10px;
  }

  .sidebar-foot {
    width: 100%;
    display: flex;
    justify-content: center;
  }

  .site-card {
    padding: 8px;
  }

  .site-copy {
    display: none;
  }

  .page-content {
    padding: 22px 22px 36px;
  }

  .topbar {
    padding: 0 22px;
  }
}

@media (max-width: 860px) {
  .shell {
    display: block;
  }

  .sidebar {
    position: fixed;
    top: auto;
    bottom: 0;
    left: 0;
    right: 0;
    z-index: 60;
    flex-direction: row;
    align-items: center;
    width: 100%;
    height: 64px;
    padding: 5px 6px calc(5px + env(safe-area-inset-bottom, 0px));
    background: rgba(6, 13, 23, 0.96);
    border-right: none;
    border-top: 1px solid var(--border-default);
    backdrop-filter: blur(14px);
  }

  .sidebar::after {
    display: none;
  }

  .brand,
  .sidebar-foot {
    display: none;
  }

  .nav {
    flex-direction: row;
    align-items: stretch;
    justify-content: space-around;
    gap: 2px;
    width: 100%;
    overflow: visible;
  }

  .nav-item {
    flex: 1;
    flex-direction: column;
    gap: 2px;
    width: auto;
    height: 52px;
    min-height: 52px;
    padding: 4px 2px;
    border-radius: 8px;
    font-size: 10px;
    line-height: 1.2;
  }

  .nav-label {
    position: static;
    width: auto;
    height: auto;
    overflow: visible;
    clip: auto;
    white-space: nowrap;
  }

  .nav-item.is-active {
    background: rgba(246, 167, 35, 0.11);
    border-color: transparent;
  }

  .nav-item.is-active::before {
    display: none;
  }

  .nav-item svg {
    width: 19px;
    height: 19px;
  }

  .topbar {
    height: 58px;
    padding: 0 14px;
    gap: 8px;
  }

  .crumb-root,
  .crumb-sep,
  .topbar-divider {
    display: none;
  }

  .topbar-right {
    gap: 6px;
  }

  .conn-label {
    display: none;
  }

  .conn-pill {
    width: 30px;
    height: 30px;
    padding: 0;
    justify-content: center;
  }

  .page-content {
    padding: 16px 14px calc(84px + env(safe-area-inset-bottom, 0px));
  }
}

@media (max-width: 640px) {
  .user-chip {
    display: none;
  }

  .sync-label,
  .logout-label {
    display: none;
  }

  .sync-btn,
  .logout-btn {
    width: 32px;
    padding: 0;
    justify-content: center;
  }
}
</style>
