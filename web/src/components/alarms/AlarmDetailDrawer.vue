<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  AlertCircle,
  Check,
  Clock3,
  Droplets,
  ImageOff,
  Info,
  LoaderCircle,
  LockKeyhole,
  RefreshCw,
} from 'lucide-vue-next'
import { ApiError, acknowledgeAlarm, getAlarm, getDevice, resolveAlarm } from '@/api'
import type { Alarm, Device, SprayCommand, WsActuatorStateData, WsDeviceStatusData } from '@/api/types'
import { getErrorMessage } from '@/api/http'
import BaseDrawer from '@/components/ui/BaseDrawer.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import StatusBadge from '@/components/ui/StatusBadge.vue'
import { useNow } from '@/composables/useNow'
import { subscribeMonitorEvent } from '@/composables/useMonitorSocket'
import { useResync } from '@/composables/useSync'
import { toast } from '@/composables/useToast'
import {
  alarmLevelLabel,
  alarmLevelTone,
  alarmSourceLabel,
  alarmStatusLabel,
  alarmStatusTone,
  alarmTypeLabel,
  commandActionLabel,
  commandStatusLabel,
  commandStatusTone,
  estimateCommandEnd,
  failureReasonLabel,
  formatBbox,
  formatClock,
  formatConfidence,
  formatCountdown,
  formatDateTime,
  formatMetricWithUnit,
  formatShortDateTime,
  shortId,
} from '@/utils/format'

const props = withDefaults(
  defineProps<{
    open: boolean
    alarmId: string | null
    initialAlarm?: Alarm | null
  }>(),
  {
    initialAlarm: null,
  },
)

const emit = defineEmits<{
  close: []
  updated: [alarm: Alarm]
}>()

const alarm = ref<Alarm | null>(null)
const detailLoading = ref(false)
const detailError = ref('')
const deviceStates = ref<Record<string, Device>>({})
const note = ref('')
const ackLoading = ref(false)
const resolveLoading = ref(false)
const actionError = ref('')
const snapshotError = ref(false)
const snapshotLoading = ref(false)
const snapshotAttempt = ref(0)
const now = useNow(1000)

let detailSeq = 0

const actionBusy = computed(() => ackLoading.value || resolveLoading.value)
const isDust = computed(() => alarm.value?.type === 'DUST_EXCEEDED')
const isAi = computed(() => alarm.value?.type === 'AI_NO_HELMET')
const evidence = computed(() => alarm.value?.evidence ?? {})
const dustSamples = computed(() =>
  Array.isArray(evidence.value.samples) ? evidence.value.samples : [],
)
const commands = computed(() => alarm.value?.commands ?? [])
const commandIds = computed(() =>
  Array.isArray(evidence.value.commandIds) ? evidence.value.commandIds : [],
)
const showCommands = computed(() => isDust.value || commands.value.length > 0)
const hasAck = computed(
  () => Boolean(alarm.value?.acknowledgedAt) || alarm.value?.status === 'ACKNOWLEDGED',
)

const rawSnapshotUrl = computed(() => {
  const current = alarm.value
  if (!current) return ''
  const candidates = [current.snapshotUrl, current.evidence?.snapshotUrl]
  return (
    candidates.find((value): value is string => typeof value === 'string' && value.trim().length > 0) ??
    ''
  )
})

const snapshotSrc = computed(() => {
  const raw = rawSnapshotUrl.value
  if (!raw) return ''
  try {
    const parsed = new URL(raw, window.location.origin)
    if (parsed.origin !== window.location.origin) return ''
    if (snapshotAttempt.value > 0) {
      parsed.searchParams.set('retry', String(snapshotAttempt.value))
    }
    return `${parsed.pathname}${parsed.search}${parsed.hash}`
  } catch {
    return ''
  }
})

const snapshotUnavailableReason = computed(() => {
  if (!rawSnapshotUrl.value) return '该报警未关联可访问的抓拍图片。'
  if (!snapshotSrc.value) return '抓拍图地址不是同源快照路径，已阻止加载。'
  return '图片可能尚未生成、已过期，或快照服务暂不可用。'
})

const aiConfidencePct = computed<number | null>(() => {
  const value = evidence.value.confidence
  if (typeof value !== 'number' || !Number.isFinite(value)) return null
  const pct = value <= 1 ? value * 100 : value
  return Math.max(0, Math.min(100, pct))
})

const aiTypeLabel = computed(() => {
  const raw = evidence.value.type
  if (!raw) return '未佩戴安全帽'
  if (raw === 'NO_HELMET' || raw === 'AI_NO_HELMET') return '未佩戴安全帽'
  return raw
})

interface ActuatorView {
  label: string
  tone: string
  pulse: boolean
  time: string
}

interface CommandView {
  command: SprayCommand
  actuator: ActuatorView
  expectedText: string
  deviceName: string
  failureText: string
  isSprayOnAcked: boolean
  actuatorIsSpraying: boolean
}

function deviceFor(command: SprayCommand): Device | null {
  return command.deviceId ? (deviceStates.value[command.deviceId] ?? null) : null
}

function actuatorViewFor(command: SprayCommand): ActuatorView {
  const device = deviceFor(command)
  if (!device) return { label: '等待设备状态', tone: 'disabled', pulse: false, time: '' }
  const time = device.actuatorStateAt ? formatClock(device.actuatorStateAt) : ''
  if (device.actuatorState === 'SPRAYING') {
    return { label: '喷淋中', tone: 'spraying', pulse: true, time }
  }
  if (device.actuatorState === 'IDLE') {
    return { label: '待机', tone: 'neutral', pulse: false, time }
  }
  return { label: '未上报', tone: 'disabled', pulse: false, time }
}

function expectedEndText(command: SprayCommand): string {
  const end = estimateCommandEnd(command)
  if (end === null) return ''
  const remaining = end - now.value
  const timeText = formatShortDateTime(end)
  if (remaining > 0) {
    return `预计 ${timeText} 结束 · 剩余 ${formatCountdown(remaining)}`
  }
  return `预计 ${timeText} 结束 · 已到预计时间`
}

function commandSourceLabel(source: string): string {
  if (source === 'AUTO') return '自动联动'
  if (source === 'MANUAL') return '人工下发'
  return source
}

const commandViews = computed<CommandView[]>(() =>
  commands.value.map((command) => {
    const device = deviceFor(command)
    const actuator = actuatorViewFor(command)
    const failureText = command.failureReason
      ? failureReasonLabel(command.failureReason)
      : '未返回具体失败原因'
    return {
      command,
      actuator,
      expectedText: expectedEndText(command),
      deviceName: command.deviceName || device?.name || shortId(command.deviceId),
      failureText,
      isSprayOnAcked: command.status === 'ACKED' && command.action === 'SPRAY_ON',
      actuatorIsSpraying: device?.actuatorState === 'SPRAYING',
    }
  }),
)

watch(
  () => [alarm.value?.id, rawSnapshotUrl.value] as const,
  ([, url]) => {
    snapshotAttempt.value = 0
    snapshotError.value = false
    snapshotLoading.value = Boolean(url)
  },
)

function applyAlarm(data: Alarm, replaceCommands: boolean): Alarm {
  const prev = alarm.value && alarm.value.id === data.id ? alarm.value : null
  let nextCommands: SprayCommand[]
  if (data.commands && data.commands.length > 0) {
    nextCommands = [...data.commands].sort((a, b) => b.createdAt - a.createdAt)
  } else if (replaceCommands) {
    nextCommands = data.commands ? [...data.commands] : []
  } else {
    nextCommands = prev?.commands ?? []
  }
  const next: Alarm = {
    ...(prev ?? {}),
    ...data,
    evidence: data.evidence ?? prev?.evidence ?? {},
    commands: nextCommands,
  }
  alarm.value = next
  return next
}

async function ensureDeviceStates(ids: string[]): Promise<void> {
  const missing = Array.from(new Set(ids.filter((id): id is string => Boolean(id)))).filter(
    (id) => !(id in deviceStates.value),
  )
  if (missing.length === 0) return
  const results = await Promise.allSettled(missing.map((id) => getDevice(id)))
  const next = { ...deviceStates.value }
  results.forEach((result, index) => {
    const id = missing[index]
    if (result.status === 'fulfilled' && id && result.value) {
      next[id] = result.value
    }
  })
  deviceStates.value = next
}

async function loadDetail(targetId: string | null = props.alarmId): Promise<void> {
  if (!targetId || !props.open) return
  const seq = ++detailSeq
  detailLoading.value = true
  detailError.value = ''
  try {
    const result = await getAlarm(targetId)
    if (seq !== detailSeq || !props.open || props.alarmId !== targetId) return
    const applied = applyAlarm(result, true)
    emit('updated', applied)
    void ensureDeviceStates((applied.commands ?? []).map((item) => item.deviceId))
  } catch (error) {
    if (seq !== detailSeq) return
    detailError.value = getErrorMessage(error, '加载报警详情失败')
  } finally {
    if (seq === detailSeq) {
      detailLoading.value = false
    }
  }
}

function onSnapshotLoad(): void {
  snapshotLoading.value = false
  snapshotError.value = false
}

function onSnapshotError(): void {
  snapshotLoading.value = false
  snapshotError.value = true
}

function retrySnapshot(): void {
  snapshotError.value = false
  snapshotLoading.value = true
  snapshotAttempt.value += 1
}

function handleActionFailure(error: unknown, fallback: string): void {
  const currentId = alarm.value?.id ?? null
  if (error instanceof ApiError && error.status === 409) {
    actionError.value = `${error.message || '报警状态已发生变化'}；已刷新最新状态，请确认后重试。`
    void loadDetail(currentId)
  } else {
    actionError.value = getErrorMessage(error, fallback)
  }
}

async function handleAcknowledge(): Promise<void> {
  const current = alarm.value
  if (!current || current.status !== 'OPEN' || actionBusy.value) return
  ackLoading.value = true
  actionError.value = ''
  try {
    const result = await acknowledgeAlarm(current.id, note.value)
    if (result && result.id === current.id) {
      const applied = applyAlarm(result, false)
      emit('updated', applied)
    }
    toast.success('报警已确认，可继续跟进处置', '状态已更新')
    note.value = ''
    await loadDetail(current.id)
  } catch (error) {
    handleActionFailure(error, '确认报警失败，请稍后重试')
  } finally {
    ackLoading.value = false
  }
}

async function handleResolve(): Promise<void> {
  const current = alarm.value
  if (!current || current.status === 'RESOLVED' || actionBusy.value) return
  resolveLoading.value = true
  actionError.value = ''
  try {
    const result = await resolveAlarm(current.id, note.value)
    if (result && result.id === current.id) {
      const applied = applyAlarm(result, false)
      emit('updated', applied)
    }
    toast.success('报警已关闭，处理记录已保存', '状态已更新')
    note.value = ''
    await loadDetail(current.id)
  } catch (error) {
    handleActionFailure(error, '关闭报警失败，请稍后重试')
  } finally {
    resolveLoading.value = false
  }
}

watch(
  () => [props.open, props.alarmId] as const,
  ([isOpen, id], old) => {
    if (isOpen && id) {
      const isNew = !old || !old[0] || old[1] !== id || alarm.value?.id !== id
      if (isNew) {
        detailSeq += 1
        note.value = ''
        actionError.value = ''
        detailError.value = ''
        snapshotError.value = false
        snapshotAttempt.value = 0
        deviceStates.value = {}
        alarm.value =
          props.initialAlarm && props.initialAlarm.id === id ? props.initialAlarm : null
      }
      void loadDetail(id)
    } else if (!isOpen) {
      detailSeq += 1
      detailLoading.value = false
    }
  },
  { immediate: true },
)

useResync(async () => {
  if (props.open && props.alarmId) {
    await loadDetail(props.alarmId)
  }
})

function handleAlarmUpdated(data: Alarm): void {
  if (!props.open || !alarm.value || !data || data.id !== alarm.value.id) return
  const applied = applyAlarm(data, false)
  emit('updated', applied)
}

function handleCommandUpdated(command: SprayCommand): void {
  if (!props.open || !alarm.value || !command || !command.id) return
  const current = alarm.value
  const list = current.commands ?? []
  const evidenceIds = new Set(current.evidence?.commandIds ?? [])
  const exists = list.some((item) => item.id === command.id)
  if (!exists && command.alarmId !== current.id && !evidenceIds.has(command.id)) return

  const nextList = exists
    ? list.map((item) => (item.id === command.id ? { ...item, ...command } : item))
    : [command, ...list]
  nextList.sort((a, b) => b.createdAt - a.createdAt)
  const next: Alarm = { ...current, commands: nextList }
  alarm.value = next
  emit('updated', next)
  if (command.deviceId) void ensureDeviceStates([command.deviceId])
}

function handleActuatorState(data: WsActuatorStateData): void {
  if (!props.open || !alarm.value || !data || !data.deviceId) return
  const relevant =
    Boolean(deviceStates.value[data.deviceId]) ||
    (alarm.value.commands ?? []).some((item) => item.deviceId === data.deviceId)
  if (!relevant) return
  const prev = deviceStates.value[data.deviceId]
  if (prev) {
    deviceStates.value = {
      ...deviceStates.value,
      [data.deviceId]: { ...prev, actuatorState: data.state, actuatorStateAt: data.at },
    }
  } else {
    void ensureDeviceStates([data.deviceId])
  }
}

function handleDeviceStatus(data: WsDeviceStatusData): void {
  if (!props.open || !alarm.value || !data || !data.deviceId) return
  const prev = deviceStates.value[data.deviceId]
  const relevant =
    Boolean(prev) || (alarm.value.commands ?? []).some((item) => item.deviceId === data.deviceId)
  if (!relevant) return
  if (!prev) {
    void ensureDeviceStates([data.deviceId])
    return
  }
  const actuatorChanged =
    data.actuatorState !== undefined && data.actuatorState !== prev.actuatorState
  const nextDevice: Device = {
    ...prev,
    name: data.name || prev.name,
    pointId: data.pointId || prev.pointId,
    enabled: data.enabled,
    status: data.status,
    actuatorState:
      data.actuatorState !== undefined ? data.actuatorState : prev.actuatorState,
    actuatorStateAt: actuatorChanged ? Date.now() : prev.actuatorStateAt,
  }
  deviceStates.value = { ...deviceStates.value, [data.deviceId]: nextDevice }
}

const unsubscribers: Array<() => void> = []

onMounted(() => {
  unsubscribers.push(
    subscribeMonitorEvent('ALARM_UPDATED', handleAlarmUpdated),
    subscribeMonitorEvent('COMMAND_UPDATED', handleCommandUpdated),
    subscribeMonitorEvent('ACTUATOR_STATE_CHANGED', handleActuatorState),
    subscribeMonitorEvent('DEVICE_STATUS_CHANGED', handleDeviceStatus),
  )
})

onBeforeUnmount(() => {
  for (const unsubscribe of unsubscribers) unsubscribe()
  unsubscribers.length = 0
  detailSeq += 1
})
</script>

<template>
  <BaseDrawer :open="open" title="报警详情" :width="620" @close="emit('close')">
    <template #header>
      <div v-if="alarm" class="drawer-head">
        <div class="drawer-badges">
          <StatusBadge
            :tone="alarmLevelTone(alarm.level)"
            dot
            :pulse="alarm.level === 'CRITICAL' && alarm.status !== 'RESOLVED'"
          >
            {{ alarmLevelLabel(alarm.level) }}
          </StatusBadge>
          <StatusBadge
            :tone="alarmStatusTone(alarm.status)"
            dot
            :pulse="alarm.status === 'OPEN'"
          >
            {{ alarmStatusLabel(alarm.status) }}
          </StatusBadge>
          <span class="drawer-type">{{ alarmTypeLabel(alarm.type) }}</span>
        </div>
        <h2 class="drawer-title">{{ alarmTypeLabel(alarm.type) }}报警</h2>
        <p class="drawer-id mono" :title="alarm.id">报警 ID · {{ alarm.id }}</p>
      </div>
      <div v-else class="drawer-head">
        <h2 class="drawer-title">报警详情</h2>
        <p class="drawer-id">正在读取报警信息…</p>
      </div>
    </template>

    <div v-if="detailLoading && !alarm" class="drawer-loading" aria-busy="true">
      <div class="skeleton sk-line sk-line--lg" />
      <div class="skeleton sk-block sk-block--facts" />
      <div class="skeleton sk-block sk-block--evidence" />
      <p class="loading-text"><LoaderCircle :size="15" class="spin" /> 正在加载报警详情…</p>
    </div>

    <ErrorState
      v-else-if="detailError && !alarm"
      :message="detailError"
      compact
      @retry="loadDetail()"
    />

    <div v-else-if="alarm" class="detail">
      <div v-if="detailError" class="inline-alert inline-alert--warning" role="status">
        <AlertCircle :size="16" aria-hidden="true" />
        <span>详情同步失败：{{ detailError }}</span>
        <button type="button" class="link" @click="loadDetail()">重试</button>
      </div>

      <div v-if="detailLoading" class="sync-hint" role="status">
        <LoaderCircle :size="13" class="spin" aria-hidden="true" />
        正在同步最新详情…
      </div>

      <div v-if="actionError" class="inline-alert inline-alert--error" role="alert">
        <AlertCircle :size="16" aria-hidden="true" />
        <span>{{ actionError }}</span>
      </div>

      <!-- Overview -->
      <section class="detail-section overview">
        <dl class="fact-grid">
          <div>
            <dt>报警点位</dt>
            <dd>{{ alarm.pointName || '—' }}</dd>
          </div>
          <div>
            <dt>关联设备</dt>
            <dd>{{ alarm.deviceName || '—' }}</dd>
          </div>
          <div>
            <dt>触发时间</dt>
            <dd class="num">{{ formatDateTime(alarm.triggeredAt) }}</dd>
          </div>
          <div>
            <dt>报警来源</dt>
            <dd>{{ alarmSourceLabel(alarm.source) }}</dd>
          </div>
        </dl>

        <ol class="timeline" aria-label="报警处理进度">
          <li class="tl-step is-done">
            <span class="tl-dot" aria-hidden="true"><Check :size="11" /></span>
            <div class="tl-copy">
              <p class="tl-title">报警触发</p>
              <p class="tl-meta num">{{ formatDateTime(alarm.triggeredAt) }}</p>
            </div>
          </li>
          <li
            class="tl-step"
            :class="{
              'is-done': hasAck,
              'is-skipped': !hasAck && alarm.status === 'RESOLVED',
            }"
          >
            <span class="tl-dot" aria-hidden="true"><Check v-if="hasAck" :size="11" /></span>
            <div class="tl-copy">
              <p class="tl-title">确认报警</p>
              <p v-if="alarm.acknowledgedAt" class="tl-meta">
                <span class="num">{{ formatDateTime(alarm.acknowledgedAt) }}</span>
                · {{ alarm.acknowledgedBy || '—' }}
              </p>
              <p v-else class="tl-meta">
                {{ alarm.status === 'RESOLVED' ? '未单独确认，直接关闭' : '等待处理人确认' }}
              </p>
            </div>
          </li>
          <li class="tl-step" :class="{ 'is-done': alarm.status === 'RESOLVED' }">
            <span class="tl-dot" aria-hidden="true">
              <Check v-if="alarm.status === 'RESOLVED'" :size="11" />
            </span>
            <div class="tl-copy">
              <p class="tl-title">关闭报警</p>
              <p v-if="alarm.resolvedAt" class="tl-meta">
                <span class="num">{{ formatDateTime(alarm.resolvedAt) }}</span>
                · {{ alarm.resolvedBy || '—' }}
              </p>
              <p v-else class="tl-meta">等待核实后关闭</p>
            </div>
          </li>
        </ol>

        <div v-if="alarm.status === 'RESOLVED' && alarm.resolveNote" class="resolve-note">
          <span class="resolve-label">处理备注</span>
          <p>{{ alarm.resolveNote }}</p>
        </div>
      </section>

      <!-- Fixed evidence -->
      <section class="detail-section">
        <div class="section-title-row">
          <h3>固定证据</h3>
          <span class="locked-tag">
            <LockKeyhole :size="12" aria-hidden="true" />
            创建时锁定
          </span>
        </div>

        <!-- Dust evidence -->
        <template v-if="isDust">
          <dl class="fact-grid fact-grid--evidence">
            <div>
              <dt>触发 PM10 值</dt>
              <dd class="dust-trigger num">
                {{ formatMetricWithUnit('pm10', evidence.pm10 ?? null) }}
              </dd>
            </div>
            <div>
              <dt>判定阈值</dt>
              <dd class="num">{{ formatMetricWithUnit('pm10', evidence.threshold ?? null) }}</dd>
            </div>
            <div>
              <dt>连续超限样本</dt>
              <dd class="num">{{ evidence.consecutiveCount ?? dustSamples.length }} 条</dd>
            </div>
            <div>
              <dt>关联设备</dt>
              <dd>{{ alarm.deviceName || '—' }}</dd>
            </div>
          </dl>

          <div class="evidence-block">
            <div class="evidence-block-head">
              <h4>触发样本</h4>
              <span class="num">共 {{ dustSamples.length }} 条</span>
            </div>
            <div v-if="dustSamples.length > 0" class="table-wrap samples-wrap">
              <table class="data-table sample-table">
                <thead>
                  <tr>
                    <th scope="col">样本</th>
                    <th scope="col">PM10（μg/m³）</th>
                    <th scope="col">设备测量时间</th>
                    <th scope="col">服务端接收时间</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="(sample, index) in dustSamples" :key="`${sample.ts}-${index}`">
                    <td class="cell-muted">#{{ index + 1 }}</td>
                    <td class="cell-strong">{{ formatMetricWithUnit('pm10', sample.pm10) }}</td>
                    <td class="num">{{ formatDateTime(sample.ts) }}</td>
                    <td class="num">{{ sample.receivedAt ? formatDateTime(sample.receivedAt) : '—' }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
            <div v-else class="inline-alert inline-alert--warning">
              <AlertCircle :size="15" aria-hidden="true" />
              <span>证据中未包含触发样本明细，请以触发值与阈值记录为准。</span>
            </div>
          </div>
          <p class="evidence-note">
            证据快照在报警创建时写入，后续读数变化不会改写；关联喷淋命令状态为实时数据。
          </p>
        </template>

        <!-- AI evidence -->
        <template v-else-if="isAi">
          <div class="snapshot-frame">
            <template v-if="snapshotSrc && !snapshotError">
              <img
                :key="snapshotSrc"
                :src="snapshotSrc"
                class="snapshot-img"
                :class="{ 'is-loading': snapshotLoading }"
                alt="未佩戴安全帽识别抓拍证据（带检测框）"
                @load="onSnapshotLoad"
                @error="onSnapshotError"
              />
              <div v-if="snapshotLoading" class="snapshot-loading" role="status">
                <LoaderCircle :size="18" class="spin" aria-hidden="true" />
                正在加载抓拍图…
              </div>
            </template>
            <div v-else class="snapshot-placeholder">
              <span class="ph-icon" aria-hidden="true"><ImageOff :size="25" /></span>
              <p class="ph-title">{{ snapshotError ? '抓拍图加载失败' : '暂无抓拍图证据' }}</p>
              <p class="ph-desc">{{ snapshotUnavailableReason }}</p>
              <p class="ph-path mono">{{ rawSnapshotUrl || '未提供 snapshotUrl' }}</p>
              <button
                v-if="snapshotSrc && snapshotError"
                type="button"
                class="btn btn--secondary btn--sm"
                @click="retrySnapshot"
              >
                <RefreshCw :size="13" aria-hidden="true" />
                重新加载抓拍图
              </button>
            </div>
          </div>

          <dl class="fact-grid fact-grid--evidence">
            <div>
              <dt>识别置信度</dt>
              <dd>
                <span class="conf-value num">{{ formatConfidence(evidence.confidence) }}</span>
                <div
                  v-if="aiConfidencePct !== null"
                  class="conf-bar"
                  role="meter"
                  aria-label="识别置信度"
                  aria-valuemin="0"
                  aria-valuemax="100"
                  :aria-valuenow="Math.round(aiConfidencePct)"
                >
                  <span :style="{ width: `${aiConfidencePct}%` }" />
                </div>
              </dd>
            </div>
            <div>
              <dt>识别事件</dt>
              <dd>
                {{ aiTypeLabel }}
                <span class="code-chip">{{ evidence.type || 'NO_HELMET' }}</span>
              </dd>
            </div>
            <div>
              <dt>检测框坐标</dt>
              <dd class="num">[{{ formatBbox(evidence.bbox) }}]</dd>
            </div>
            <div>
              <dt>事件发生时间</dt>
              <dd class="num">{{ formatDateTime(evidence.eventTs ?? alarm.triggeredAt) }}</dd>
            </div>
            <div>
              <dt>关联摄像头</dt>
              <dd>
                {{ alarm.deviceName || '—' }}
                <span v-if="evidence.cameraId" class="sub-id mono">ID {{ evidence.cameraId }}</span>
              </dd>
            </div>
            <div>
              <dt>事件 ID</dt>
              <dd class="mono break">{{ evidence.eventId || '—' }}</dd>
            </div>
          </dl>
          <p class="evidence-note">
            抓拍图为确认危险行为时保存的证据，检测框坐标为提交帧像素坐标；图片不可用时展示占位提示。
          </p>
        </template>

        <template v-else>
          <pre class="raw-evidence">{{ JSON.stringify(evidence, null, 2) }}</pre>
        </template>
      </section>

      <!-- Linked commands -->
      <section v-if="showCommands" class="detail-section">
        <div class="section-title-row">
          <h3>关联喷淋命令</h3>
          <span class="section-count">{{ commands.length > 0 ? `${commands.length} 条` : '未联动' }}</span>
        </div>

        <div v-if="commandViews.length > 0" class="command-list">
          <article
            v-for="view in commandViews"
            :key="view.command.id"
            class="command-card"
            :class="`command-card--${view.command.status.toLowerCase()}`"
          >
            <div class="cmd-head">
              <div class="cmd-title-wrap">
                <span class="cmd-icon" aria-hidden="true"><Droplets :size="15" /></span>
                <div>
                  <p class="cmd-title">
                    {{ commandActionLabel(view.command.action) }}
                    <span
                      v-if="view.command.action === 'SPRAY_ON' && view.command.durationSec"
                      class="cmd-duration"
                    >
                      {{ view.command.durationSec }} 秒
                    </span>
                  </p>
                  <p class="cmd-sub">{{ commandSourceLabel(view.command.source) }}</p>
                </div>
              </div>
              <StatusBadge
                :tone="commandStatusTone(view.command.status)"
                dot
                :pulse="view.command.status === 'PENDING' || view.command.status === 'SENT'"
              >
                {{ commandStatusLabel(view.command.status) }}
              </StatusBadge>
            </div>

            <dl class="cmd-facts">
              <div>
                <dt>喷淋器</dt>
                <dd>{{ view.deviceName }}</dd>
              </div>
              <div>
                <dt>创建时间</dt>
                <dd class="num">{{ formatShortDateTime(view.command.createdAt) }}</dd>
              </div>
              <div>
                <dt>回执时间</dt>
                <dd class="num">
                  {{ view.command.ackedAt ? formatShortDateTime(view.command.ackedAt) : '—' }}
                </dd>
              </div>
              <div>
                <dt>完成时间</dt>
                <dd class="num">
                  {{ view.command.finishedAt ? formatShortDateTime(view.command.finishedAt) : '—' }}
                </dd>
              </div>
            </dl>

            <div class="cmd-state-row">
              <span class="cmd-state-label">设备实际状态</span>
              <StatusBadge :tone="view.actuator.tone" dot :pulse="view.actuator.pulse">
                <Droplets v-if="view.actuator.tone === 'spraying'" :size="12" aria-hidden="true" />
                {{ view.actuator.label }}
              </StatusBadge>
              <span v-if="view.actuator.time" class="cmd-state-time num">{{ view.actuator.time }}</span>
              <span v-if="view.expectedText" class="cmd-expected num">
                <Clock3 :size="12" aria-hidden="true" />
                {{ view.expectedText }}
              </span>
            </div>

            <div
              v-if="view.command.status === 'FAILED' || view.command.status === 'TIMEOUT'"
              class="cmd-failure"
            >
              <AlertCircle :size="14" aria-hidden="true" />
              <span>失败原因：{{ view.failureText }}</span>
              <code v-if="view.command.failureReason" class="code-chip" :title="view.command.failureReason">
                {{ view.command.failureReason }}
              </code>
            </div>

            <p v-if="view.isSprayOnAcked && !view.actuatorIsSpraying" class="cmd-hint">
              命令已被设备接受；实际是否喷水以设备上报的执行器状态为准。
            </p>
          </article>
        </div>

        <div v-else-if="commandIds.length > 0" class="inline-alert inline-alert--info">
          <Info :size="16" aria-hidden="true" />
          <span>
            证据中记录了 {{ commandIds.length }} 条关联命令，但命令详情暂不可用，请稍后刷新详情。
          </span>
        </div>

        <div v-else class="inline-alert inline-alert--warning">
          <Droplets :size="16" aria-hidden="true" />
          <span>
            <strong>未联动喷淋</strong>：报警触发时该监测点没有可用的已启用喷淋器，因此未创建自动喷淋命令。
          </span>
        </div>

        <p class="commands-note">
          命令“已接受”只表示设备收到指令；实际喷淋状态以执行器回传为准，预计结束时间按回执时间与喷淋时长估算。
        </p>
      </section>
    </div>

    <template #footer>
      <template v-if="alarm">
        <div v-if="alarm.status !== 'RESOLVED'" class="action-panel">
          <label class="field" for="alarm-note">
            <span class="field-label">
              处理备注
              <span class="optional">（可选）</span>
            </span>
            <textarea
              id="alarm-note"
              v-model="note"
              class="textarea action-note"
              rows="2"
              maxlength="500"
              placeholder="记录现场核实情况、处置措施或关闭原因…"
              :disabled="actionBusy || detailLoading"
            />
          </label>
          <div class="action-row">
            <span class="action-hint">
              {{
                alarm.status === 'OPEN'
                  ? '可先确认再关闭，也可核实后直接关闭'
                  : '报警已确认，核实后可关闭'
              }}
            </span>
            <div class="action-buttons">
              <button
                v-if="alarm.status === 'OPEN'"
                type="button"
                class="btn btn--secondary"
                :disabled="actionBusy || detailLoading"
                @click="handleAcknowledge"
              >
                <LoaderCircle v-if="ackLoading" :size="15" class="spin" aria-hidden="true" />
                {{ ackLoading ? '确认中…' : '确认报警' }}
              </button>
              <button
                type="button"
                class="btn btn--primary"
                :disabled="actionBusy || detailLoading"
                @click="handleResolve"
              >
                <LoaderCircle v-if="resolveLoading" :size="15" class="spin" aria-hidden="true" />
                {{ resolveLoading ? '关闭中…' : '关闭报警' }}
              </button>
            </div>
          </div>
        </div>
        <div v-else class="resolved-footer">
          <div class="resolved-copy">
            <Check :size="16" aria-hidden="true" />
            <span>该报警已关闭，不可重新打开。</span>
            <span v-if="alarm.resolvedAt" class="num resolved-when">
              {{ formatDateTime(alarm.resolvedAt) }} · {{ alarm.resolvedBy || '—' }}
            </span>
          </div>
          <button type="button" class="btn btn--secondary btn--sm" @click="emit('close')">关闭面板</button>
        </div>
      </template>
      <div v-else class="footer-loading">
        <span>正在加载报警详情…</span>
        <button type="button" class="btn btn--secondary btn--sm" @click="emit('close')">关闭</button>
      </div>
    </template>
  </BaseDrawer>
</template>

<style scoped>
.drawer-head {
  min-width: 0;
}

.drawer-badges {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  margin-bottom: 8px;
}

.drawer-type {
  color: var(--text-muted);
  font-size: 12px;
  font-weight: 500;
}

.drawer-title {
  color: var(--text-primary);
  font-size: 19px;
  font-weight: 650;
  line-height: 1.35;
  letter-spacing: -0.01em;
}

.drawer-id {
  margin-top: 4px;
  color: var(--text-muted);
  font-size: 11px;
  overflow-wrap: anywhere;
}

/* Loading */
.drawer-loading {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.sk-line--lg {
  width: 46%;
  height: 18px;
}

.sk-block--facts {
  height: 142px;
}

.sk-block--evidence {
  height: 220px;
}

.loading-text {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  color: var(--text-muted);
  font-size: 12.5px;
}

.detail {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.detail-section {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.overview {
  padding: 15px 16px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: rgba(8, 19, 33, 0.45);
}

.sync-hint {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--text-muted);
  font-size: 11.5px;
}

.section-title-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.section-title-row h3 {
  color: var(--text-primary);
  font-size: 14px;
  font-weight: 650;
  letter-spacing: 0.005em;
}

.section-count {
  color: var(--text-muted);
  font-size: 12px;
}

.locked-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--text-muted);
  font-size: 11px;
}

/* Facts */
.fact-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 18px;
}

.fact-grid > div {
  min-width: 0;
}

.fact-grid dt {
  color: var(--text-muted);
  font-size: 11.5px;
  line-height: 1.4;
}

.fact-grid dd {
  margin-top: 3px;
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 500;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.fact-grid--evidence {
  padding: 14px 15px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: rgba(8, 19, 33, 0.35);
}

.dust-trigger {
  color: var(--amber-text) !important;
  font-weight: 650 !important;
}

.break {
  overflow-wrap: anywhere;
  word-break: break-all;
}

.sub-id {
  display: block;
  margin-top: 2px;
  color: var(--text-muted);
  font-size: 10.5px;
  font-weight: 400;
}

/* Timeline */
.timeline {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
  margin-top: 15px;
  padding-top: 14px;
  border-top: 1px solid var(--border-subtle);
}

.tl-step {
  position: relative;
  display: flex;
  align-items: flex-start;
  gap: 8px;
  min-width: 0;
}

.tl-dot {
  display: grid;
  place-items: center;
  width: 18px;
  height: 18px;
  flex: none;
  margin-top: 1px;
  border-radius: 50%;
  border: 1px solid var(--border-strong);
  background: var(--bg-input);
  color: transparent;
}

.tl-step.is-done .tl-dot {
  border-color: var(--green-border);
  background: var(--green-soft);
  color: var(--green-text);
}

.tl-step.is-skipped .tl-dot {
  border-color: var(--border-default);
  border-style: dashed;
}

.tl-copy {
  min-width: 0;
}

.tl-title {
  color: var(--text-muted);
  font-size: 12px;
  font-weight: 550;
  line-height: 1.45;
}

.tl-step.is-done .tl-title {
  color: var(--text-primary);
}

.tl-meta {
  margin-top: 2px;
  color: var(--text-muted);
  font-size: 10.5px;
  line-height: 1.45;
  overflow-wrap: anywhere;
}

.resolve-note {
  margin-top: 13px;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: rgba(143, 173, 205, 0.055);
}

.resolve-label {
  color: var(--text-muted);
  font-size: 11px;
}

.resolve-note p {
  margin-top: 3px;
  color: var(--text-secondary);
  font-size: 12.5px;
  line-height: 1.6;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

/* Evidence */
.evidence-block {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.evidence-block-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  color: var(--text-muted);
  font-size: 11.5px;
}

.evidence-block-head h4 {
  color: var(--text-secondary);
  font-size: 12.5px;
  font-weight: 600;
}

.samples-wrap {
  border-radius: var(--radius-sm);
}

.sample-table {
  min-width: 460px;
  font-size: 12px;
}

.sample-table th,
.sample-table td {
  padding: 8px 10px;
  white-space: nowrap;
}

.evidence-note,
.commands-note {
  color: var(--text-muted);
  font-size: 11.5px;
  line-height: 1.6;
}

.snapshot-frame {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  aspect-ratio: 16 / 9;
  width: 100%;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-md);
  background:
    linear-gradient(135deg, rgba(143, 173, 205, 0.05) 25%, transparent 25%) 0 0 / 18px 18px,
    linear-gradient(225deg, rgba(143, 173, 205, 0.05) 25%, transparent 25%) 0 0 / 18px 18px,
    #071321;
  overflow: hidden;
}

.snapshot-img {
  width: 100%;
  height: 100%;
  object-fit: contain;
  background: #040b14;
  transition: opacity 160ms ease;
}

.snapshot-img.is-loading {
  opacity: 0;
}

.snapshot-loading {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--text-muted);
  font-size: 12px;
  background: rgba(7, 19, 33, 0.86);
}

.snapshot-placeholder {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 7px;
  padding: 20px;
  text-align: center;
}

.ph-icon {
  display: grid;
  place-items: center;
  width: 46px;
  height: 46px;
  border-radius: 12px;
  border: 1px solid var(--border-default);
  background: rgba(143, 173, 205, 0.07);
  color: var(--text-muted);
}

.ph-title {
  color: var(--text-secondary);
  font-size: 13.5px;
  font-weight: 600;
}

.ph-desc {
  max-width: 330px;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.55;
}

.ph-path {
  max-width: 100%;
  margin-bottom: 4px;
  color: var(--text-faint);
  font-size: 10.5px;
  overflow-wrap: anywhere;
}

.conf-value {
  color: var(--text-primary);
  font-size: 16px;
  font-weight: 650;
}

.conf-bar {
  height: 5px;
  margin-top: 6px;
  border-radius: 999px;
  background: rgba(143, 173, 205, 0.14);
  overflow: hidden;
}

.conf-bar span {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: linear-gradient(90deg, var(--amber), var(--red));
}

.raw-evidence {
  margin: 0;
  padding: 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--bg-input);
  color: var(--text-secondary);
  font-family: var(--font-mono);
  font-size: 11.5px;
  overflow-x: auto;
}

/* Commands */
.command-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.command-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 13px 14px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: rgba(8, 19, 33, 0.45);
}

.command-card--failed,
.command-card--timeout {
  border-color: rgba(255, 95, 84, 0.28);
}

.cmd-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.cmd-title-wrap {
  display: flex;
  align-items: flex-start;
  gap: 9px;
  min-width: 0;
}

.cmd-icon {
  display: grid;
  place-items: center;
  width: 29px;
  height: 29px;
  flex: none;
  border: 1px solid var(--teal-border);
  border-radius: 8px;
  background: var(--teal-soft);
  color: var(--teal-text);
}

.cmd-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 600;
  line-height: 1.4;
}

.cmd-duration {
  padding: 1px 5px;
  border: 1px solid var(--border-subtle);
  border-radius: 4px;
  background: rgba(143, 173, 205, 0.08);
  color: var(--text-secondary);
  font-size: 10.5px;
  font-weight: 500;
}

.cmd-sub {
  margin-top: 1px;
  color: var(--text-muted);
  font-size: 11px;
  line-height: 1.4;
}

.cmd-facts {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px 16px;
}

.cmd-facts dt {
  color: var(--text-muted);
  font-size: 11px;
}

.cmd-facts dd {
  margin-top: 1px;
  color: var(--text-secondary);
  font-size: 12px;
  overflow-wrap: anywhere;
}

.cmd-state-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px 9px;
  padding-top: 9px;
  border-top: 1px dashed var(--border-subtle);
}

.cmd-state-label {
  color: var(--text-muted);
  font-size: 11.5px;
}

.cmd-state-time {
  color: var(--text-faint);
  font-size: 10.5px;
}

.cmd-expected {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--amber-text);
  font-size: 11.5px;
  margin-left: auto;
}

.cmd-failure {
  display: flex;
  align-items: flex-start;
  flex-wrap: wrap;
  gap: 5px 7px;
  padding: 8px 10px;
  border: 1px solid var(--red-border);
  border-radius: var(--radius-sm);
  background: var(--red-soft);
  color: var(--red-text);
  font-size: 12px;
  line-height: 1.5;
}

.cmd-failure svg {
  flex: none;
  margin-top: 1px;
}

.cmd-hint {
  color: var(--text-muted);
  font-size: 11.5px;
  line-height: 1.5;
}

/* Footer actions */
.action-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.optional {
  color: var(--text-faint);
  font-weight: 400;
}

.action-note {
  min-height: 60px;
  font-size: 13px;
}

.action-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.action-hint {
  color: var(--text-muted);
  font-size: 11.5px;
}

.action-buttons {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}

.resolved-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.resolved-copy {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  color: var(--green-text);
  font-size: 12.5px;
}

.resolved-when {
  color: var(--text-muted);
  font-size: 11.5px;
}

.footer-loading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  color: var(--text-muted);
  font-size: 12.5px;
}

@media (max-width: 560px) {
  .fact-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .timeline {
    grid-template-columns: minmax(0, 1fr);
    gap: 12px;
  }

  .cmd-facts {
    grid-template-columns: minmax(0, 1fr);
  }

  .cmd-expected {
    margin-left: 0;
    width: 100%;
  }

  .action-buttons {
    width: 100%;
    margin-left: 0;
  }

  .action-buttons .btn {
    flex: 1;
  }
}
</style>
