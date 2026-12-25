<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  Activity,
  AlertCircle,
  Cctv,
  Droplets,
  Eye,
  EyeOff,
  LoaderCircle,
  LockKeyhole,
  UserRound,
} from 'lucide-vue-next'
import { getErrorMessage } from '@/api/http'
import { loginWithPassword } from '@/composables/useAuth'
import { toast } from '@/composables/useToast'

const route = useRoute()
const router = useRouter()

const username = ref('')
const password = ref('')
const showPassword = ref(false)
const submitting = ref(false)
const errorMessage = ref('')

const sessionExpired = computed(() => route.query.expired === '1')

const features = [
  { icon: Activity, title: '实时遥测', text: '环境传感器持续上报，趋势曲线随现场同步更新。' },
  { icon: Droplets, title: '联动处置', text: '扬尘超限触发喷淋，报警确认与关闭全程留痕。' },
  { icon: Cctv, title: '视频与现场', text: 'HLS 直播、AI 识别证据与三维点位一屏掌握。' },
]

function clearError() {
  if (errorMessage.value) errorMessage.value = ''
}

async function handleSubmit() {
  if (submitting.value) return
  errorMessage.value = ''

  const trimmedUsername = username.value.trim()
  if (!trimmedUsername) {
    errorMessage.value = '请输入用户名'
    return
  }
  if (!password.value) {
    errorMessage.value = '请输入密码'
    return
  }

  submitting.value = true
  try {
    await loginWithPassword(trimmedUsername, password.value)
    toast.success('登录成功，正在进入监控工作台')
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : ''
    const target =
      redirect.startsWith('/') && !redirect.startsWith('//') && !redirect.startsWith('/login')
        ? redirect
        : '/dashboard'
    await router.replace(target)
  } catch (error) {
    errorMessage.value = getErrorMessage(error, '登录失败，请检查账号和密码')
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <section class="login-visual" aria-label="平台简介">
      <header class="visual-brand">
        <span class="brand-mark" aria-hidden="true">
          <svg viewBox="0 0 40 40" role="presentation">
            <rect x="1" y="1" width="38" height="38" rx="11" fill="#10233a" stroke="rgba(246,167,35,.55)" />
            <path d="M10.5 28.5V15.2L20 9l9.5 6.2v13.3" fill="none" stroke="#f6a723" stroke-width="2.3" stroke-linejoin="round" />
            <path d="M15 28.5v-7.2h10v7.2" fill="none" stroke="#2dd4bf" stroke-width="2.1" stroke-linejoin="round" />
            <circle cx="20" cy="16.8" r="2.1" fill="#ffbe45" />
            <path d="M8 32.2h24" stroke="rgba(246,167,35,.5)" stroke-width="2" stroke-linecap="round" />
          </svg>
        </span>
        <span class="visual-brand-copy">
          <strong>筑安智控</strong>
          <small>建筑安全智能监控平台</small>
        </span>
      </header>

      <div class="visual-main">
        <div class="visual-copy">
          <p class="visual-kicker">
            <span class="kicker-dot" aria-hidden="true" />
            单工地安全运营原型
          </p>
          <h1>把现场风险，<br />变成可响应的行动</h1>
          <p class="visual-lead">
            从环境遥测、扬尘预警与自动喷淋，到视频识别和三维现场，全链路汇聚在同一块监测屏。
          </p>

          <ul class="feature-list">
            <li v-for="item in features" :key="item.title" class="feature-item">
              <span class="feature-icon" aria-hidden="true">
                <component :is="item.icon" :size="17" :stroke-width="1.9" />
              </span>
              <div>
                <p class="feature-title">{{ item.title }}</p>
                <p class="feature-text">{{ item.text }}</p>
              </div>
            </li>
          </ul>
        </div>

        <div class="plan-wrap" aria-hidden="true">
          <div class="plan-frame">
            <div class="plan-head">
              <span>示意现场平面</span>
              <span class="mono plan-code">SITE 01</span>
            </div>
            <svg class="plan-svg" viewBox="0 0 300 336" role="presentation">
              <defs>
                <pattern id="login-plan-grid" width="20" height="20" patternUnits="userSpaceOnUse">
                  <path d="M 20 0 L 0 0 0 20" fill="none" stroke="rgba(143,173,205,0.13)" stroke-width="0.7" />
                </pattern>
                <radialGradient id="login-plan-glow" cx="50%" cy="50%" r="50%">
                  <stop offset="0%" stop-color="#f6a723" stop-opacity="0.28" />
                  <stop offset="100%" stop-color="#f6a723" stop-opacity="0" />
                </radialGradient>
              </defs>

              <rect x="0" y="0" width="300" height="336" fill="url(#login-plan-grid)" />
              <path
                d="M26 44 L222 24 L276 112 L264 262 L116 310 L38 248 Z"
                fill="rgba(45,212,191,0.035)"
                stroke="rgba(143,173,205,0.42)"
                stroke-width="1.2"
                stroke-dasharray="5 4"
              />
              <path d="M64 92 L156 78 L176 142 L84 158 Z" fill="rgba(104,183,255,0.06)" stroke="rgba(143,173,205,0.34)" stroke-width="1" />
              <path d="M184 160 L246 150 L250 226 L190 238 Z" fill="rgba(104,183,255,0.05)" stroke="rgba(143,173,205,0.3)" stroke-width="1" />
              <path d="M72 210 L142 200 L150 258 L80 270 Z" fill="rgba(104,183,255,0.04)" stroke="rgba(143,173,205,0.28)" stroke-width="1" />

              <path d="M84 126 L120 118 L170 100 L230 190" fill="none" stroke="rgba(246,167,35,0.5)" stroke-width="1.2" stroke-dasharray="3 4" />
              <path d="M84 126 L112 234 L170 100" fill="none" stroke="rgba(45,212,191,0.38)" stroke-width="1.2" stroke-dasharray="3 4" />

              <circle cx="84" cy="126" r="30" fill="url(#login-plan-glow)" />
              <circle cx="84" cy="126" r="17" fill="none" stroke="rgba(246,167,35,0.55)" stroke-width="1.2" />
              <circle cx="84" cy="126" r="7" fill="#f6a723" stroke="#08111d" stroke-width="2" />
              <text x="96" y="112" fill="#ffc766" font-size="10" font-family="IBM Plex Sans Variable, Noto Sans CJK SC, sans-serif">材料堆场</text>

              <circle cx="170" cy="100" r="17" fill="none" stroke="rgba(45,212,191,0.5)" stroke-width="1.2" />
              <circle cx="170" cy="100" r="6" fill="#2dd4bf" stroke="#08111d" stroke-width="2" />
              <text x="182" y="96" fill="#7cecdf" font-size="10" font-family="IBM Plex Sans Variable, Noto Sans CJK SC, sans-serif">主入口</text>

              <circle cx="112" cy="234" r="16" fill="none" stroke="rgba(104,183,255,0.46)" stroke-width="1.2" />
              <circle cx="112" cy="234" r="6" fill="#68b7ff" stroke="#08111d" stroke-width="2" />
              <text x="124" y="238" fill="#a7d4ff" font-size="10" font-family="IBM Plex Sans Variable, Noto Sans CJK SC, sans-serif">作业区</text>

              <path d="M28 28 h12 M28 28 v12 M272 28 h-12 M272 28 v12 M28 308 h12 M28 308 v-12 M272 308 h-12 M272 308 v-12" stroke="rgba(246,167,35,0.65)" stroke-width="1.4" />
              <text x="42" y="320" fill="rgba(143,173,205,0.58)" font-size="8.5" font-family="IBM Plex Mono, monospace">X + / Z +</text>
            </svg>
            <div class="plan-legend">
              <span><i class="legend-dot legend-dot--amber" />监测点</span>
              <span><i class="legend-dot legend-dot--teal" />在线设备</span>
              <span><i class="legend-dot legend-dot--blue" />视频监控</span>
            </div>
          </div>
        </div>
      </div>

      <footer class="visual-foot">
        <span>环境监测</span>
        <span>报警处置</span>
        <span>三维现场</span>
        <span>视频识别</span>
        <span class="visual-copy-note">本科实验原型 · 单工地演示环境</span>
      </footer>
    </section>

    <section class="login-panel">
      <div class="login-box">
        <div class="mobile-brand">
          <span class="brand-mark" aria-hidden="true">
            <svg viewBox="0 0 40 40" role="presentation">
              <rect x="1" y="1" width="38" height="38" rx="11" fill="#10233a" stroke="rgba(246,167,35,.55)" />
              <path d="M10.5 28.5V15.2L20 9l9.5 6.2v13.3" fill="none" stroke="#f6a723" stroke-width="2.3" stroke-linejoin="round" />
              <path d="M15 28.5v-7.2h10v7.2" fill="none" stroke="#2dd4bf" stroke-width="2.1" stroke-linejoin="round" />
              <circle cx="20" cy="16.8" r="2.1" fill="#ffbe45" />
            </svg>
          </span>
          <span>
            <strong>筑安智控</strong>
            <small>建筑安全智能监控平台</small>
          </span>
        </div>

        <div class="login-heading">
          <p class="login-kicker">现场安全运营工作台</p>
          <h2>登录监控平台</h2>
          <p class="login-sub">使用管理员分配的平台账号登录，查看现场态势与处理报警。</p>
        </div>

        <div v-if="sessionExpired && !errorMessage" class="inline-alert inline-alert--warning login-alert" role="status">
          <AlertCircle :size="16" aria-hidden="true" />
          <span>登录状态已失效，请重新登录后继续操作。</span>
        </div>

        <form class="login-form" novalidate @submit.prevent="handleSubmit">
          <div class="field">
            <label class="field-label" for="login-username">用户名</label>
            <div class="login-input-wrap">
              <UserRound :size="17" aria-hidden="true" />
              <input
                id="login-username"
                v-model="username"
                class="input login-input"
                type="text"
                name="username"
                autocomplete="username"
                placeholder="请输入用户名"
                :aria-invalid="Boolean(errorMessage)"
                :disabled="submitting"
                autofocus
                @input="clearError"
              />
            </div>
          </div>

          <div class="field">
            <label class="field-label" for="login-password">密码</label>
            <div class="login-input-wrap">
              <LockKeyhole :size="17" aria-hidden="true" />
              <input
                id="login-password"
                v-model="password"
                class="input login-input login-input--password"
                :type="showPassword ? 'text' : 'password'"
                name="password"
                autocomplete="current-password"
                placeholder="请输入密码"
                :aria-invalid="Boolean(errorMessage)"
                :disabled="submitting"
                @input="clearError"
              />
              <button
                type="button"
                class="password-toggle"
                :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                :title="showPassword ? '隐藏密码' : '显示密码'"
                tabindex="-1"
                @click="showPassword = !showPassword"
              >
                <component :is="showPassword ? EyeOff : Eye" :size="17" aria-hidden="true" />
              </button>
            </div>
          </div>

          <div v-if="errorMessage" class="inline-alert inline-alert--error login-alert" role="alert">
            <AlertCircle :size="16" aria-hidden="true" />
            <span>{{ errorMessage }}</span>
          </div>

          <button type="submit" class="btn btn--primary btn--lg login-submit" :disabled="submitting">
            <LoaderCircle v-if="submitting" :size="17" class="spin" aria-hidden="true" />
            {{ submitting ? '正在验证账号…' : '登录平台' }}
          </button>
        </form>

        <div class="login-foot">
          <p>账号由管理员统一分配，角色权限由服务端强制校验。</p>
          <p class="login-foot-meta">建筑安全智能监控平台 · 单工地原型</p>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.login-page {
  display: grid;
  grid-template-columns: minmax(0, 1.16fr) minmax(420px, 0.84fr);
  min-height: 100dvh;
  background: var(--bg-deep);
}

/* ---------- Visual side ---------- */
.login-visual {
  position: relative;
  display: flex;
  flex-direction: column;
  min-height: 100dvh;
  padding: 36px 46px 28px;
  overflow: hidden;
  background-color: #07111e;
  background-image:
    radial-gradient(680px 460px at 84% 18%, rgba(246, 167, 35, 0.1), transparent 62%),
    radial-gradient(720px 520px at 8% 92%, rgba(45, 212, 191, 0.08), transparent 62%),
    linear-gradient(rgba(143, 173, 205, 0.04) 1px, transparent 1px),
    linear-gradient(90deg, rgba(143, 173, 205, 0.04) 1px, transparent 1px);
  background-size: auto, auto, 48px 48px, 48px 48px;
  border-right: 1px solid var(--border-subtle);
}

.login-visual::before {
  content: "";
  position: absolute;
  inset: 0;
  pointer-events: none;
  background: linear-gradient(115deg, transparent 55%, rgba(6, 13, 23, 0.5) 100%);
}

.login-visual::after {
  content: "";
  position: absolute;
  left: 46px;
  right: 46px;
  top: 0;
  height: 2px;
  background: linear-gradient(90deg, var(--amber), rgba(246, 167, 35, 0.1) 42%, transparent 75%);
}

.visual-brand {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 12px;
}

.brand-mark {
  display: block;
  width: 40px;
  height: 40px;
  flex: none;
}

.brand-mark svg {
  width: 100%;
  height: 100%;
}

.visual-brand-copy {
  display: flex;
  flex-direction: column;
  line-height: 1.25;
}

.visual-brand-copy strong {
  color: var(--text-primary);
  font-size: 18px;
  font-weight: 700;
  letter-spacing: 0.02em;
}

.visual-brand-copy small {
  margin-top: 2px;
  color: var(--text-muted);
  font-size: 11px;
  letter-spacing: 0.05em;
}

.visual-main {
  position: relative;
  z-index: 1;
  flex: 1;
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(220px, 292px);
  align-items: center;
  gap: 36px;
  padding: 28px 0;
}

.visual-copy {
  min-width: 0;
  max-width: 530px;
}

.visual-kicker {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 5px 11px 5px 9px;
  border: 1px solid var(--amber-border);
  border-radius: var(--radius-pill);
  background: var(--amber-soft);
  color: var(--amber-text);
  font-size: 12px;
  font-weight: 550;
  letter-spacing: 0.02em;
}

.kicker-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--amber);
  box-shadow: 0 0 0 3px rgba(246, 167, 35, 0.18);
}

.visual-copy h1 {
  margin-top: 22px;
  color: #f6f9fc;
  font-size: clamp(36px, 3.6vw, 52px);
  font-weight: 700;
  line-height: 1.22;
  letter-spacing: -0.03em;
}

.visual-lead {
  max-width: 470px;
  margin-top: 20px;
  color: var(--text-secondary);
  font-size: 14.5px;
  line-height: 1.85;
}

.feature-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
  margin-top: 34px;
}

.feature-item {
  display: flex;
  align-items: flex-start;
  gap: 12px;
}

.feature-icon {
  display: grid;
  place-items: center;
  width: 34px;
  height: 34px;
  flex: none;
  border: 1px solid var(--border-default);
  border-radius: 9px;
  background: rgba(16, 34, 56, 0.85);
  color: var(--amber-text);
}

.feature-item:nth-child(2) .feature-icon {
  color: var(--teal-text);
}

.feature-item:nth-child(3) .feature-icon {
  color: var(--blue-text);
}

.feature-title {
  color: var(--text-primary);
  font-size: 13.5px;
  font-weight: 600;
  line-height: 1.4;
}

.feature-text {
  margin-top: 2px;
  color: var(--text-muted);
  font-size: 12.5px;
  line-height: 1.55;
}

/* ---------- Blueprint card ---------- */
.plan-wrap {
  min-width: 0;
}

.plan-frame {
  position: relative;
  padding: 14px 14px 12px;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-lg);
  background: rgba(9, 21, 37, 0.8);
  box-shadow: 0 24px 60px rgba(0, 0, 0, 0.35), inset 0 1px 0 rgba(255, 255, 255, 0.04);
  backdrop-filter: blur(6px);
}

.plan-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 8px;
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 600;
}

.plan-code {
  color: var(--text-muted);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.05em;
}

.plan-svg {
  width: 100%;
  height: auto;
  border: 1px solid var(--border-subtle);
  border-radius: 8px;
  background: rgba(6, 14, 25, 0.7);
}

.plan-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 12px;
  margin-top: 10px;
  color: var(--text-muted);
  font-size: 10.5px;
}

.plan-legend span {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.legend-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  display: inline-block;
}

.legend-dot--amber {
  background: var(--amber);
}

.legend-dot--teal {
  background: var(--teal);
}

.legend-dot--blue {
  background: var(--blue);
}

.visual-foot {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 18px;
  padding-top: 16px;
  border-top: 1px solid var(--border-subtle);
  color: var(--text-muted);
  font-size: 12px;
}

.visual-foot > span:not(.visual-copy-note) {
  position: relative;
}

.visual-copy-note {
  margin-left: auto;
  color: var(--text-faint);
  font-size: 11.5px;
}

/* ---------- Login panel ---------- */
.login-panel {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100dvh;
  padding: 40px 36px;
  background:
    radial-gradient(520px 320px at 100% 0%, rgba(45, 212, 191, 0.055), transparent 68%),
    #091423;
}

.login-box {
  width: 100%;
  max-width: 372px;
}

.mobile-brand {
  display: none;
  align-items: center;
  gap: 11px;
  margin-bottom: 34px;
}

.mobile-brand > span:last-child {
  display: flex;
  flex-direction: column;
  line-height: 1.25;
}

.mobile-brand strong {
  font-size: 17px;
  font-weight: 700;
  color: var(--text-primary);
}

.mobile-brand small {
  margin-top: 2px;
  font-size: 11px;
  color: var(--text-muted);
}

.login-kicker {
  color: var(--amber-text);
  font-size: 12.5px;
  font-weight: 600;
  letter-spacing: 0.04em;
}

.login-heading h2 {
  margin-top: 8px;
  color: var(--text-primary);
  font-size: 27px;
  font-weight: 700;
  line-height: 1.3;
  letter-spacing: -0.02em;
}

.login-sub {
  margin-top: 8px;
  color: var(--text-muted);
  font-size: 13px;
  line-height: 1.7;
}

.login-form {
  display: flex;
  flex-direction: column;
  gap: 17px;
  margin-top: 28px;
}

.login-input-wrap {
  position: relative;
  display: flex;
  align-items: center;
}

.login-input-wrap > svg {
  position: absolute;
  left: 12px;
  color: var(--text-muted);
  pointer-events: none;
}

.login-input {
  min-height: 46px;
  padding-left: 38px;
  padding-right: 12px;
  font-size: 14px;
  background: #081423;
}

.login-input--password {
  padding-right: 42px;
}

.login-input:hover {
  border-color: var(--border-strong);
}

.login-input:focus {
  border-color: var(--amber);
  box-shadow: 0 0 0 3px rgba(246, 167, 35, 0.15);
}

.password-toggle {
  position: absolute;
  right: 4px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--text-muted);
  transition:
    color var(--speed-fast) ease,
    background-color var(--speed-fast) ease;
}

.password-toggle:hover {
  color: var(--text-primary);
  background: rgba(143, 173, 205, 0.1);
}

.login-alert {
  margin-top: 16px;
}

.login-form .login-alert {
  margin-top: 0;
}

.login-submit {
  width: 100%;
  min-height: 46px;
  margin-top: 2px;
  font-size: 14.5px;
}

.login-foot {
  margin-top: 26px;
  padding-top: 18px;
  border-top: 1px solid var(--border-subtle);
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.65;
}

.login-foot-meta {
  margin-top: 4px;
  color: var(--text-faint);
  font-size: 11.5px;
}

@media (max-width: 1160px) {
  .visual-main {
    grid-template-columns: minmax(0, 1fr);
  }

  .plan-wrap {
    display: none;
  }

  .visual-copy {
    max-width: 560px;
  }
}

@media (max-width: 1000px) {
  .login-page {
    grid-template-columns: minmax(0, 1fr);
  }

  .login-visual {
    display: none;
  }

  .login-panel {
    align-items: flex-start;
    padding: 32px 22px 40px;
    background-color: #07111e;
    background-image:
      radial-gradient(560px 400px at 90% 0%, rgba(246, 167, 35, 0.09), transparent 64%),
      linear-gradient(rgba(143, 173, 205, 0.035) 1px, transparent 1px),
      linear-gradient(90deg, rgba(143, 173, 205, 0.035) 1px, transparent 1px);
    background-size: auto, 44px 44px, 44px 44px;
  }

  .login-box {
    margin: auto;
    padding: 28px 24px;
    border: 1px solid var(--border-subtle);
    border-radius: var(--radius-lg);
    background: rgba(11, 25, 43, 0.88);
    box-shadow: var(--shadow-card);
  }

  .mobile-brand {
    display: flex;
  }
}

@media (max-width: 480px) {
  .login-panel {
    padding: 18px 14px 28px;
  }

  .login-box {
    padding: 24px 18px;
  }

  .login-heading h2 {
    font-size: 24px;
  }
}
</style>
