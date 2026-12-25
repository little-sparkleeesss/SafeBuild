<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch, type Component } from 'vue'
import { RouterLink } from 'vue-router'
import {
  Activity,
  AlertCircle,
  Cctv,
  Clock3,
  Droplets,
  Gauge,
  Info,
  LoaderCircle,
  MapPin,
  RefreshCw,
  Square,
  Thermometer,
  Wind,
} from 'lucide-vue-next'
import {
  createDeviceCommand,
  getDevice,
  getLatestTelemetry,
  getTelemetryHistory,
  listDeviceCommands,
} from '@/api'
import type {
  CommandAction,
  Device,
  LatestTelemetry,
  MetricKey,
  SprayCommand,
  TelemetryInterval,
  TelemetrySample,
  WsActuatorStateData,
  WsDeviceStatusData,
  WsTelemetryData,
} from '@/api/types'
import { getErrorMessage } from '@/api/http'
import TelemetryChart from '@/components/charts/TelemetryChart.vue'
import BaseDrawer from '@/components/ui/BaseDrawer.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import SegmentedControl from '@/components/ui/SegmentedControl.vue'
import StatusBadge from '@/components/ui/StatusBadge.vue'
import { useNow } from '@/composables/useNow'
import { subscribeMonitorEvent } from '@/composables/useMonitorSocket'
import { useResync } from '@/composables/useSync'
import {
  METRICS,
  commandActionLabel,
  commandStatusLabel,
  commandStatusTone,
  deviceStatusLabel,
  deviceStatusTone,
  deviceTypeLabel,
  estimateCommandEnd,
  failureReasonLabel,
  formatClock,
  formatCountdown,
  formatDateTime,
  formatMetricValue,
  formatShortDateTime,
  shortId,
} from '@/utils/format'

type RangeKey = '15m' | '1h' | '6h' | '24h' | '7d'

const RANGE_OPTIONS: Array<{ key: RangeKey; label: string; ms: number }> = [
  { key: '15m', label: '近 15 分钟', ms: 15 * 60_000 },
  { key: '1h', label: '近 1 小时', ms: 60 * 60_000 },
  { key: '6h', label: '近 6 小时', ms: 6 * 60 * 60_000 },
  { key: '24h', label: '近 24 小时', ms: 24 * 60 * 60_000 },
  { key: '7d', label: '近 7 天', ms: 7 * 24 * 60 * 60_000 },
]

const INTERVAL_OPTIONS: Array<{ value: TelemetryInterval; label: string }> = [
  { value: 'raw', label: '原始' },
  { value: '1m', label: '1 分钟' },
  { value: '5m', label: '5 分钟' },
]

const QUICK_DURATIONS = [30, 60, 120]
const COMMAND_PAGE_SIZE = 20
const SECONDARY_METRICS = METRICS.filter((metric) => metric.key !== 'pm10')

const props = withDefaults(
  defineProps<{
    open: boolean
    deviceId: string | null
    initialDevice?: Device | null
  }>(),
  {
    initialDevice: null,
  },
)

const emit = defineEmits<{
  close: []
  updated: [device: Device]
}>()

interface CommandFeedback {
  tone: 'info' | 'error' | 'success' | 'warning'
  title: string
  message: string
}

interface HistoryView {
  command: SprayCommand
  expectedText: string
  failureText: string
}

const device = ref<Device | null>(null)
const detailLoading = ref(false)
const syncing = ref(false)
const detailError = ref('')

const commands = ref<SprayCommand[]>([])
const commandsTotal = ref(0)
const commandsPage = ref(1)
const commandsError = ref('')
const commandsLoadingMore = ref(false)

const latestItem = ref<LatestTelemetry | null>(null)
const latestOther = ref<LatestTelemetry | null>(null)
const latestError = ref('')

const durationSec = ref<number | string>(60)
const commandSubmitting = ref(false)
const commandError = ref('')
const commandFeedback = ref<CommandFeedback | null>(null)

const chartMetric = ref<MetricKey>('pm10')
const chartInterval = ref<TelemetryInterval>('raw')
const chartRangeKey = ref<RangeKey>('1h')
const chartPoints = ref<TelemetrySample[]>([])
const chartFrom = ref<number | undefined>(undefined)
const chartTo = ref<number | undefined>(undefined)
const chartLoading = ref(false)
const chartError = ref<string | null>(null)
const chartLoadedKey = ref('')

const now = useNow(1000)

let detailSeq = 0
let chartSeq = 0
let aggTimer: ReturnType<typeof setTimeout> | null = null

/* ---------- Computed ---------- */
const isSprinkler = computed(() => device.value?.type === 'SPRINKLER')
const isSensor = computed(() => device.value?.type === 'ENV_SENSOR')
const isCamera = computed(() => device.value?.type === 'CAMERA')
const isDisabled = computed(() => device.value?.status === 'DISABLED')
const isOffline = computed(() => device.value?.status === 'OFFLINE')

const typeIcon = computed<Component>(() => {
  if (device.value?.type === 'SPRINKLER') return Droplets
  if (device.value?.type === 'CAMERA') return Cctv
  return Activity
})

const actuatorState = computed(() => device.value?.actuatorState ?? null)
const actuatorStateLabel = computed(() => {
  if (actuatorState.value === 'SPRAYING') return '喷淋中'
  if (actuatorState.value === 'IDLE') return '待机'
  return '尚未上报'
})

const canControl = computed(
  () =>
    Boolean(device.value) &&
    !isDisabled.value &&
    !commandSubmitting.value &&
    !detailLoading.value &&
    !syncing.value,
)

const chartRange = computed(
  () => RANGE_OPTIONS.find((item) => item.key === chartRangeKey.value) ?? RANGE_OPTIONS[1],
)
const chartRangeMs = computed(() => chartRange.value?.ms ?? 3_600_000)

const activeSprayCommand = computed<SprayCommand | null>(() => {
  if (actuatorState.value !== 'SPRAYING') return null
  const sorted = [...commands.value].sort((a, b) => b.createdAt - a.createdAt)
  for (const command of sorted) {
    if (command.status !== 'ACKED') continue
    if (command.action === 'SPRAY_OFF') return null
    if (command.action === 'SPRAY_ON') return command
  }
  return null
})

const activeSprayEnd = computed<number | null>(() => {
  const command = activeSprayCommand.value
  return command ? estimateCommandEnd(command) : null
})

const activeSprayEndLabel = computed(() => {
  const end = activeSprayEnd.value
  if (end === null) return ''
  const remaining = end - now.value
  if (remaining > 0) {
    return `预计 ${formatDateTime(end)} 结束 · 剩余 ${formatCountdown(remaining)}`
  }
  return `预计 ${formatDateTime(end)} 结束 · 已到预计时间，等待设备上报停喷状态`
})

const commandViews = computed<HistoryView[]>(() =>
  commands.value.map((command) => {
    const end = estimateCommandEnd(command)
    const expectedText = end === null ? '' : `预计 ${formatShortDateTime(end)} 结束`
    let failureText = ''
    if (command.status === 'FAILED' || command.status === 'TIMEOUT') {
      failureText = command.failureReason
        ? failureReasonLabel(command.failureReason)
        : '未返回具体失败原因'
    }
    return { command, expectedText, failureText }
  }),
)

function makeChartKey(deviceId: string): string {
  return `${deviceId}|${chartMetric.value}|${chartInterval.value}|${chartRangeKey.value}`
}

/* ---------- Data helpers ---------- */
function applyDevice(next: Device): void {
  device.value = next
  emit('updated', next)
}

function updateDeviceLocal(updater: (prev: Device) => Device): void {
  const prev = device.value
  if (!prev) return
  const next = updater(prev)
  device.value = next
  emit('updated', next)
}

async function loadLatest(): Promise<void> {
  const current = device.value
  if (!current || current.type !== 'ENV_SENSOR') return
  latestError.value = ''
  try {
    const result = await getLatestTelemetry(current.pointId)
    if (device.value?.id !== current.id || device.value.pointId !== current.pointId) return
    const items = result.items ?? []
    const itemForPoint = items.find((item) => item.pointId === current.pointId) ?? null
    if (itemForPoint && itemForPoint.deviceId === current.id) {
      latestItem.value = itemForPoint
      latestOther.value = null
    } else {
      latestItem.value = null
      latestOther.value = itemForPoint
    }
  } catch (error) {
    if (device.value?.id === current.id) {
      latestError.value = getErrorMessage(error, '最新遥测加载失败')
    }
  }
}

async function loadCommandsFirstPage(): Promise<void> {
  const current = device.value
  if (!current) return
  commandsError.value = ''
  try {
    const result = await listDeviceCommands(current.id, { page: 1, size: COMMAND_PAGE_SIZE })
    if (device.value?.id !== current.id) return
    commands.value = [...(result.items ?? [])].sort((a, b) => b.createdAt - a.createdAt)
    commandsTotal.value = result.total ?? commands.value.length
    commandsPage.value = 1
  } catch (error) {
    if (device.value?.id === current.id) {
      commandsError.value = getErrorMessage(error, '命令历史加载失败')
    }
  }
}

async function loadMoreCommands(): Promise<void> {
  const current = device.value
  if (!current || commandsLoadingMore.value) return
  const nextPage = commandsPage.value + 1
  commandsLoadingMore.value = true
  commandsError.value = ''
  try {
    const result = await listDeviceCommands(current.id, { page: nextPage, size: COMMAND_PAGE_SIZE })
    if (device.value?.id !== current.id) return
    const map = new Map(commands.value.map((item) => [item.id, item]))
    for (const item of result.items ?? []) map.set(item.id, item)
    commands.value = [...map.values()].sort((a, b) => b.createdAt - a.createdAt)
    commandsPage.value = nextPage
    commandsTotal.value = result.total ?? commands.value.length
  } catch (error) {
    if (device.value?.id === current.id) {
      commandsError.value = getErrorMessage(error, '加载更多命令失败')
    }
  } finally {
    commandsLoadingMore.value = false
  }
}

async function loadTelemetry(options: { silent?: boolean } = {}): Promise<void> {
  const current = device.value
  if (!current || current.type !== 'ENV_SENSOR') {
    chartSeq += 1
    chartPoints.value = []
    chartError.value = null
    chartLoading.value = false
    chartLoadedKey.value = ''
    chartFrom.value = undefined
    chartTo.value = undefined
    return
  }

  if (aggTimer) {
    clearTimeout(aggTimer)
    aggTimer = null
  }

  const deviceId = current.id
  const metric = chartMetric.value
  const interval = chartInterval.value
  const rangeKey = chartRangeKey.value
  const key = `${deviceId}|${metric}|${interval}|${rangeKey}`
  const seq = ++chartSeq
  const rangeMs = RANGE_OPTIONS.find((item) => item.key === rangeKey)?.ms ?? 3_600_000
  const to = Date.now()
  const from = to - rangeMs
  const silent = options.silent === true

  chartLoading.value = true
  chartError.value = null
  if (!silent) {
    chartPoints.value = []
    chartFrom.value = from
    chartTo.value = to
    chartLoadedKey.value = ''
  }

  try {
    const result = await getTelemetryHistory(deviceId, { metric, from, to, interval })
    if (seq !== chartSeq) return
    chartPoints.value = [...(result.points ?? [])].sort((a, b) => a.ts - b.ts)
    chartFrom.value = result.from ?? from
    chartTo.value = result.to ?? to
    chartLoadedKey.value = key
  } catch (error) {
    if (seq !== chartSeq) return
    chartError.value = getErrorMessage(error, '遥测历史加载失败')
    chartLoadedKey.value = ''
  } finally {
    if (seq === chartSeq) {
      chartLoading.value = false
    }
  }
}

async function refreshDetail(options: { silent?: boolean } = {}): Promise<void> {
  const id = props.deviceId
  if (!id || !props.open) return

  const seq = ++detailSeq
  const silent = options.silent === true
  const hasDevice = device.value?.id === id
  detailError.value = ''

  if (silent || hasDevice) {
    syncing.value = true
  } else {
    detailLoading.value = true
  }

  try {
    const fresh = await getDevice(id)
    if (seq !== detailSeq || !props.open || props.deviceId !== id) return
    applyDevice(fresh)

    const tasks: Array<Promise<void>> = [loadCommandsFirstPage()]
    if (fresh.type === 'ENV_SENSOR') tasks.push(loadLatest())
    await Promise.allSettled(tasks)

    if (seq !== detailSeq || !props.open || props.deviceId !== id) return

    if (fresh.type === 'ENV_SENSOR') {
      const key = makeChartKey(fresh.id)
      const silentChart = silent && chartLoadedKey.value === key
      void loadTelemetry({ silent: silentChart })
    }
  } catch (error) {
    if (seq !== detailSeq) return
    detailError.value = getErrorMessage(error, '设备详情加载失败')
  } finally {
    if (seq === detailSeq) {
      detailLoading.value = false
      syncing.value = false
    }
  }
}

useResync(async () => {
  if (props.open && props.deviceId) {
    await refreshDetail({ silent: true })
  }
})

/* ---------- Chart selection ---------- */
watch([chartMetric, chartInterval, chartRangeKey], () => {
  if (props.open && device.value?.type === 'ENV_SENSOR') {
    void loadTelemetry()
  }
})

/* ---------- Commands ---------- */
function upsertCommand(command: SprayCommand): void {
  const existing = commands.value.find((item) => item.id === command.id)
  if (existing) {
    commands.value = commands.value.map((item) =>
      item.id === command.id ? { ...item, ...command } : item,
    )
  } else {
    commands.value = [command, ...commands.value].sort((a, b) => b.createdAt - a.createdAt)
    commandsTotal.value += 1
  }
}

function describeCommandResult(command: SprayCommand): CommandFeedback {
  const verb = command.action === 'SPRAY_ON' ? '开始喷淋' : '停止喷淋'
  const durationText =
    command.action === 'SPRAY_ON' && command.durationSec ? `（${command.durationSec} 秒）` : ''

  if (command.status === 'FAILED') {
    const label = command.failureReason
      ? failureReasonLabel(command.failureReason)
      : '未返回失败原因'
    const raw =
      command.failureReason && label !== command.failureReason
        ? `（${command.failureReason}）`
        : ''
    return {
      tone: 'error',
      title: '命令下发失败',
      message: `${verb}${durationText}命令未执行：${label}${raw}。设备未执行该命令，请检查设备状态后重试。`,
    }
  }
  if (command.status === 'TIMEOUT') {
    const label = command.failureReason ? failureReasonLabel(command.failureReason) : '设备回执超时'
    return {
      tone: 'error',
      title: '命令等待回执超时',
      message: `${verb}${durationText}命令在时限内未收到设备回执：${label}。请检查设备连接后重试。`,
    }
  }
  if (command.status === 'ACKED') {
    return {
      tone: 'info',
      title: '设备已接受命令',
      message: `${verb}${durationText}命令已被设备接受；实际喷淋状态以设备执行器上报为准。`,
    }
  }
  return {
    tone: 'info',
    title: '命令已提交',
    message: `${verb}${durationText}命令已提交，正在等待设备回执；实际喷淋状态以设备执行器上报为准。`,
  }
}

async function submitCommand(action: CommandAction): Promise<void> {
  const current = device.value
  if (!current || commandSubmitting.value) return
  if (current.status === 'DISABLED') {
    commandError.value = '设备已停用，无法下发喷淋命令。'
    return
  }

  commandError.value = ''
  commandFeedback.value = null

  let payload: { action: CommandAction; durationSec?: number }
  if (action === 'SPRAY_ON') {
    const duration = Number(durationSec.value)
    if (!Number.isInteger(duration) || duration < 1 || duration > 300) {
      commandError.value = '喷淋时长需为 1–300 之间的整数秒。'
      return
    }
    payload = { action: 'SPRAY_ON', durationSec: duration }
  } else {
    payload = { action: 'SPRAY_OFF' }
  }

  commandSubmitting.value = true
  try {
    const result = await createDeviceCommand(current.id, payload)
    if (props.open && device.value?.id === current.id) {
      upsertCommand(result)
      commandFeedback.value = describeCommandResult(result)
    }
  } catch (error) {
    commandError.value = getErrorMessage(error, '喷淋命令下发失败，请稍后重试')
  } finally {
    commandSubmitting.value = false
  }
}

function startSpray(): void {
  void submitCommand('SPRAY_ON')
}

function stopSpray(): void {
  void submitCommand('SPRAY_OFF')
}

function setDuration(value: number): void {
  durationSec.value = value
}

/* ---------- Realtime events ---------- */
function scheduleAggregatedRefresh(): void {
  if (aggTimer) clearTimeout(aggTimer)
  aggTimer = setTimeout(() => {
    aggTimer = null
    const current = device.value
    if (
      props.open &&
      current?.type === 'ENV_SENSOR' &&
      chartInterval.value !== 'raw' &&
      chartLoadedKey.value === makeChartKey(current.id)
    ) {
      void loadTelemetry({ silent: true })
    }
  }, 1800)
}

function handleTelemetry(data: WsTelemetryData): void {
  const current = device.value
  if (!props.open || !current || !data || data.deviceId !== current.id || !data.metrics) return

  latestItem.value = {
    pointId: data.pointId,
    deviceId: data.deviceId,
    ts: data.ts,
    receivedAt: data.receivedAt,
    metrics: { ...data.metrics },
  }
  latestOther.value = null
  latestError.value = ''

  if (current.type !== 'ENV_SENSOR') return
  if (chartLoadedKey.value !== makeChartKey(current.id)) return

  if (chartInterval.value === 'raw') {
    const value = data.metrics[chartMetric.value]
    if (typeof value !== 'number' || !Number.isFinite(value) || !Number.isFinite(data.ts)) return
    const nowTs = Date.now()
    const rangeMs = chartRangeMs.value
    const start = nowTs - rangeMs
    if (data.ts < start || data.ts > nowTs + 300_000) return
    const next = chartPoints.value.filter((point) => point.ts !== data.ts)
    next.push({ ts: data.ts, value })
    next.sort((a, b) => a.ts - b.ts)
    let trimmed = next.filter((point) => point.ts >= start)
    if (trimmed.length > 5000) trimmed = trimmed.slice(trimmed.length - 5000)
    chartPoints.value = trimmed
    chartFrom.value = start
    chartTo.value = Math.max(nowTs, data.ts)
  } else {
    scheduleAggregatedRefresh()
  }
}

function handleDeviceStatus(data: WsDeviceStatusData): void {
  const current = device.value
  if (!props.open || !current || !data || data.deviceId !== current.id) return
  const prevPointId = current.pointId
  const actuatorChanged =
    data.actuatorState !== undefined && data.actuatorState !== current.actuatorState
  const next: Device = {
    ...current,
    name: data.name || current.name,
    pointId: data.pointId || current.pointId,
    enabled: data.enabled,
    status: data.status,
    actuatorState:
      data.actuatorState !== undefined ? data.actuatorState : current.actuatorState,
    actuatorStateAt: actuatorChanged ? Date.now() : current.actuatorStateAt,
  }
  applyDevice(next)
  if (next.pointId !== prevPointId && next.type === 'ENV_SENSOR') {
    void loadLatest()
    void loadTelemetry()
  }
}

function handleActuatorState(data: WsActuatorStateData): void {
  const current = device.value
  if (!props.open || !current || !data || data.deviceId !== current.id) return
  updateDeviceLocal((prev) => ({
    ...prev,
    actuatorState: data.state,
    actuatorStateAt: data.at,
  }))
}

function handleCommandUpdated(command: SprayCommand): void {
  const current = device.value
  if (!props.open || !current || !command || !command.id || command.deviceId !== current.id) {
    return
  }
  upsertCommand(command)
}

const unsubscribers: Array<() => void> = []

onMounted(() => {
  unsubscribers.push(
    subscribeMonitorEvent('TELEMETRY_UPDATED', handleTelemetry),
    subscribeMonitorEvent('DEVICE_STATUS_CHANGED', handleDeviceStatus),
    subscribeMonitorEvent('ACTUATOR_STATE_CHANGED', handleActuatorState),
    subscribeMonitorEvent('COMMAND_UPDATED', handleCommandUpdated),
  )
})

onBeforeUnmount(() => {
  for (const unsubscribe of unsubscribers) unsubscribe()
  unsubscribers.length = 0
  detailSeq += 1
  chartSeq += 1
  if (aggTimer) {
    clearTimeout(aggTimer)
    aggTimer = null
  }
})

watch(
  () => [props.open, props.deviceId] as const,
  ([isOpen, id], old) => {
    if (isOpen && id) {
      const isNew =
        !old || !old[0] || old[1] !== id || (device.value !== null && device.value.id !== id)
      if (isNew) {
        detailSeq += 1
        chartSeq += 1
        if (aggTimer) {
          clearTimeout(aggTimer)
          aggTimer = null
        }
        device.value =
          props.initialDevice && props.initialDevice.id === id ? props.initialDevice : null
        detailError.value = ''
        detailLoading.value = false
        syncing.value = false
        commands.value = []
        commandsTotal.value = 0
        commandsPage.value = 1
        commandsError.value = ''
        commandsLoadingMore.value = false
        latestItem.value = null
        latestOther.value = null
        latestError.value = ''
        durationSec.value = 60
        commandError.value = ''
        commandFeedback.value = null
        commandSubmitting.value = false
        chartPoints.value = []
        chartError.value = null
        chartLoading.value = false
        chartLoadedKey.value = ''
        chartFrom.value = undefined
        chartTo.value = undefined
      }
      void refreshDetail()
    } else if (!isOpen) {
      detailSeq += 1
      chartSeq += 1
      if (aggTimer) {
        clearTimeout(aggTimer)
        aggTimer = null
      }
      detailLoading.value = false
      syncing.value = false
      commandSubmitting.value = false
    }
  },
  { immediate: true },
)
</script>

<template>
  <BaseDrawer
    :open="open"
    :title="device ? `${deviceTypeLabel(device.type)}设备详情` : '设备详情'"
    :width="660"
    @close="emit('close')"
  >
    <template #header>
      <div v-if="device" class="dev-head">
        <span class="dev-head-icon" :class="`dev-head-icon--${device.type.toLowerCase()}`" aria-hidden="true">
          <component :is="typeIcon" :size="21" />
        </span>
        <div class="dev-head-copy">
          <div class="dev-head-badges">
            <StatusBadge
              :tone="deviceStatusTone(device.status)"
              dot
              :pulse="device.status === 'ONLINE'"
            >
              {{ deviceStatusLabel(device.status) }}
            </StatusBadge>
            <span class="dev-type-label">{{ deviceTypeLabel(device.type) }}</span>
            <span v-if="isSprinkler && device.actuatorState === 'SPRAYING'" class="badge badge--spraying">
              <Droplets :size="12" aria-hidden="true" />
              喷淋中
            </span>
          </div>
          <h2 class="dev-title">{{ device.name }}</h2>
          <p class="dev-id mono" :title="device.id">设备 ID · {{ device.id }}</p>
        </div>
      </div>
      <div v-else class="dev-head">
        <div class="dev-head-copy">
          <h2 class="dev-title">设备详情</h2>
          <p class="dev-id">正在读取设备信息…</p>
        </div>
      </div>
    </template>

    <!-- Initial loading -->
    <div v-if="detailLoading && !device" class="drawer-skeleton" aria-busy="true">
      <div class="skeleton sk-block sk-block--facts" />
      <div class="skeleton sk-block sk-block--chart" />
      <p class="loading-text"><LoaderCircle :size="15" class="spin" /> 正在加载设备详情…</p>
    </div>

    <ErrorState
      v-else-if="detailError && !device"
      :message="detailError"
      compact
      @retry="refreshDetail()"
    />

    <div v-else-if="device" class="detail">
      <div v-if="detailError" class="inline-alert inline-alert--warning" role="status">
        <AlertCircle :size="16" aria-hidden="true" />
        <span>详情同步失败：{{ detailError }}</span>
        <button type="button" class="link" @click="refreshDetail({ silent: true })">重试</button>
      </div>
      <div v-if="syncing" class="sync-hint" role="status">
        <LoaderCircle :size="13" class="spin" aria-hidden="true" />
        正在同步设备状态…
      </div>

      <!-- Overview facts -->
      <section class="overview-box" aria-label="设备基本信息">
        <dl class="fact-grid">
          <div>
            <dt>所属监测点</dt>
            <dd>
              <MapPin :size="13" class="fact-icon" aria-hidden="true" />
              {{ device.pointName || shortId(device.pointId) }}
            </dd>
          </div>
          <div>
            <dt>启用状态</dt>
            <dd>{{ device.enabled ? '已启用' : '已停用' }}</dd>
          </div>
          <div>
            <dt>运行状态</dt>
            <dd>{{ deviceStatusLabel(device.status) }}</dd>
          </div>
          <div>
            <dt>最后活跃</dt>
            <dd class="num">{{ device.lastActiveAt ? formatDateTime(device.lastActiveAt) : '—' }}</dd>
          </div>
        </dl>
      </section>

      <!-- Sprinkler controls -->
      <section v-if="isSprinkler" class="detail-section" aria-label="喷淋控制">
        <div class="section-head">
          <div>
            <h3><Droplets :size="16" aria-hidden="true" /> 喷淋控制</h3>
            <p>命令由服务端下发至设备，实际是否喷水以设备执行器状态为准。</p>
          </div>
        </div>

        <div
          class="actuator-banner"
          :class="{
            'is-spraying': actuatorState === 'SPRAYING',
            'is-unknown': !actuatorState,
          }"
        >
          <div class="actuator-main">
            <span class="actuator-icon" aria-hidden="true"><Droplets :size="22" /></span>
            <div>
              <p class="actuator-eyebrow">设备实际执行状态</p>
              <p class="actuator-state">{{ actuatorStateLabel }}</p>
              <p v-if="actuatorState === 'SPRAYING'" class="actuator-sub">
                <template v-if="activeSprayEnd !== null">{{ activeSprayEndLabel }}</template>
                <template v-else>预计结束时间未知（未找到已接受的开始命令）</template>
              </p>
              <p v-else-if="actuatorState === 'IDLE'" class="actuator-sub">
                设备当前未喷淋，等待下一次命令或自动联动。
              </p>
              <p v-else class="actuator-sub">尚未收到设备上报的执行器状态。</p>
            </div>
          </div>
          <span v-if="device.actuatorStateAt" class="actuator-time num">
            更新于 {{ formatClock(device.actuatorStateAt) }}
          </span>
        </div>

        <div v-if="isDisabled" class="inline-alert inline-alert--warning">
          <AlertCircle :size="15" aria-hidden="true" />
          <span>设备已停用，无法下发喷淋命令。请先在设备管理中启用该设备。</span>
        </div>
        <div v-else-if="isOffline" class="inline-alert inline-alert--warning">
          <Info :size="15" aria-hidden="true" />
          <span>设备当前离线，下发命令可能会立即失败并记录原因（如 DEVICE_OFFLINE）。</span>
        </div>

        <div class="spray-control">
          <div class="duration-block">
            <label class="field-label" for="spray-duration">开始喷淋时长</label>
            <div class="duration-row">
              <div class="input-with-unit duration-input">
                <input
                  id="spray-duration"
                  v-model.number="durationSec"
                  type="number"
                  min="1"
                  max="300"
                  step="1"
                  class="input"
                  :disabled="!canControl"
                  aria-describedby="spray-duration-hint"
                />
                <span>秒</span>
              </div>
              <div class="quick-durations" role="group" aria-label="快捷时长">
                <button
                  v-for="preset in QUICK_DURATIONS"
                  :key="preset"
                  type="button"
                  class="quick-btn"
                  :class="{ 'is-active': Number(durationSec) === preset }"
                  :disabled="!canControl"
                  @click="setDuration(preset)"
                >
                  {{ preset }}s
                </button>
              </div>
            </div>
            <p id="spray-duration-hint" class="field-hint">
              允许 1–300 秒，默认 60 秒；到时由设备自动停喷。
            </p>
          </div>

          <div class="spray-actions">
            <button
              type="button"
              class="btn btn--primary"
              :disabled="!canControl"
              @click="startSpray"
            >
              <LoaderCircle v-if="commandSubmitting" :size="15" class="spin" aria-hidden="true" />
              <Droplets v-else :size="15" aria-hidden="true" />
              {{ commandSubmitting ? '正在下发…' : '开始喷淋' }}
            </button>
            <button
              type="button"
              class="btn btn--danger-ghost"
              :disabled="!canControl"
              @click="stopSpray"
            >
              <Square :size="13" aria-hidden="true" />
              立即停止
            </button>
          </div>
        </div>

        <div v-if="commandError" class="inline-alert inline-alert--error" role="alert">
          <AlertCircle :size="16" aria-hidden="true" />
          <span>{{ commandError }}</span>
        </div>

        <div
          v-if="commandFeedback"
          class="inline-alert command-feedback"
          :class="{
            'inline-alert--error': commandFeedback.tone === 'error',
            'inline-alert--warning': commandFeedback.tone === 'warning',
            'inline-alert--success': commandFeedback.tone === 'success',
            'inline-alert--info': commandFeedback.tone === 'info',
          }"
          :role="commandFeedback.tone === 'error' ? 'alert' : 'status'"
        >
          <AlertCircle v-if="commandFeedback.tone === 'error'" :size="16" aria-hidden="true" />
          <Info v-else :size="16" aria-hidden="true" />
          <div class="feedback-copy">
            <strong>{{ commandFeedback.title }}</strong>
            <p>{{ commandFeedback.message }}</p>
          </div>
        </div>
      </section>

      <!-- Sensor latest telemetry -->
      <section v-if="isSensor" class="detail-section" aria-label="最新遥测">
        <div class="section-head section-head--row">
          <div>
            <h3><Gauge :size="16" aria-hidden="true" /> 最新遥测</h3>
            <p>取该监测点最近一条已接受上报；仅当上报来自本设备时展示。</p>
          </div>
          <button
            type="button"
            class="icon-btn"
            aria-label="刷新最新遥测"
            title="刷新最新遥测"
            :disabled="syncing"
            @click="loadLatest"
          >
            <RefreshCw :size="15" :class="{ spin: syncing }" aria-hidden="true" />
          </button>
        </div>

        <div v-if="latestError" class="inline-alert inline-alert--error" role="alert">
          <AlertCircle :size="16" aria-hidden="true" />
          <span>最新遥测加载失败：{{ latestError }}</span>
          <button type="button" class="link" @click="loadLatest">重试</button>
        </div>

        <div v-else-if="latestItem" class="latest-panel">
          <div class="latest-main">
            <span class="mini-label">PM10 最新值</span>
            <div class="latest-pm num">
              {{ formatMetricValue('pm10', latestItem.metrics.pm10) }}
              <small>μg/m³</small>
            </div>
            <p class="latest-time num">
              测量 {{ formatDateTime(latestItem.ts) }}
              <span class="meta-sep">·</span>
              接收 {{ formatClock(latestItem.receivedAt) }}
            </p>
          </div>
          <div class="latest-grid">
            <div v-for="metric in SECONDARY_METRICS" :key="metric.key" class="latest-cell">
              <span class="mini-label">
                <component
                  :is="
                    metric.key === 'noise'
                      ? Activity
                      : metric.key === 'temperature'
                        ? Thermometer
                        : metric.key === 'humidity'
                          ? Droplets
                          : Wind
                  "
                  :size="12"
                  aria-hidden="true"
                />
                {{ metric.label }}
              </span>
              <span class="latest-value num">
                {{ formatMetricValue(metric.key, latestItem.metrics[metric.key]) }}
                <small>{{ metric.unit }}</small>
              </span>
            </div>
          </div>
        </div>

        <div v-else-if="latestOther" class="inline-alert">
          <Info :size="16" aria-hidden="true" />
          <span>
            本设备暂无最新上报；该监测点最近一条遥测来自其他设备
            <span class="mono">{{ shortId(latestOther.deviceId) }}</span>（{{ formatClock(latestOther.receivedAt) }}）。
          </span>
        </div>

        <EmptyState
          v-else-if="!detailLoading && !syncing"
          title="暂无最新遥测"
          description="等待设备上报数据，或该监测点尚未收到任何遥测。"
          :icon="Activity"
          compact
        />
        <p v-else class="inline-loading" role="status">
          <LoaderCircle :size="14" class="spin" aria-hidden="true" />
          正在加载最新遥测…
        </p>
      </section>

      <!-- Sensor history chart -->
      <section v-if="isSensor" class="detail-section" aria-label="遥测历史">
        <div class="section-head">
          <div>
            <h3><Activity :size="16" aria-hidden="true" /> 遥测历史</h3>
            <p>选择指标、聚合粒度与时间范围查看历史曲线，原始数据支持实时滚动更新。</p>
          </div>
        </div>

        <div class="chart-toolbar">
          <label class="toolbar-field">
            <span>指标</span>
            <select v-model="chartMetric" class="select select--sm">
              <option v-for="metric in METRICS" :key="metric.key" :value="metric.key">
                {{ metric.label }}
              </option>
            </select>
          </label>
          <div class="toolbar-field toolbar-field--interval">
            <span>聚合粒度</span>
            <SegmentedControl
              v-model="chartInterval"
              :options="INTERVAL_OPTIONS"
              size="sm"
              aria-label="聚合粒度"
            />
          </div>
          <label class="toolbar-field">
            <span>时间范围</span>
            <select v-model="chartRangeKey" class="select select--sm">
              <option v-for="range in RANGE_OPTIONS" :key="range.key" :value="range.key">
                {{ range.label }}
              </option>
            </select>
          </label>
        </div>

        <TelemetryChart
          :points="chartPoints"
          :metric="chartMetric"
          :interval="chartInterval"
          :range-ms="chartRangeMs"
          :from="chartFrom"
          :to="chartTo"
          :loading="chartLoading"
          :error="chartError"
          :height="228"
          empty-title="暂无遥测数据"
          :empty-description="`所选时间范围（${chartRange?.label ?? '近 1 小时'}）内暂无该设备的上报数据。`"
          @retry="loadTelemetry()"
        />
      </section>

      <!-- Sprinkler command history -->
      <section v-if="isSprinkler" class="detail-section" aria-label="命令历史">
        <div class="section-head section-head--row">
          <div>
            <h3><Clock3 :size="16" aria-hidden="true" /> 命令历史</h3>
            <p>共 {{ commandsTotal }} 条记录，按创建时间倒序展示；状态随实时事件更新。</p>
          </div>
          <button
            type="button"
            class="icon-btn"
            aria-label="刷新命令历史"
            title="刷新命令历史"
            :disabled="syncing"
            @click="loadCommandsFirstPage"
          >
            <RefreshCw :size="15" :class="{ spin: syncing }" aria-hidden="true" />
          </button>
        </div>

        <div v-if="commandsError" class="inline-alert inline-alert--error" role="alert">
          <AlertCircle :size="16" aria-hidden="true" />
          <span>{{ commandsError }}</span>
          <button type="button" class="link" @click="loadCommandsFirstPage">重试</button>
        </div>

        <div v-if="commandViews.length > 0" class="history-list">
          <article
            v-for="view in commandViews"
            :key="view.command.id"
            class="history-item"
            :class="`history-item--${view.command.status.toLowerCase()}`"
          >
            <div class="hist-head">
              <div class="hist-title-wrap">
                <span
                  class="hist-icon"
                  :class="{ 'is-on': view.command.action === 'SPRAY_ON' }"
                  aria-hidden="true"
                >
                  <component
                    :is="view.command.action === 'SPRAY_ON' ? Droplets : Square"
                    :size="14"
                  />
                </span>
                <div>
                  <div class="hist-title-row">
                    <span class="hist-title">{{ commandActionLabel(view.command.action) }}</span>
                    <span
                      v-if="view.command.action === 'SPRAY_ON' && view.command.durationSec"
                      class="hist-duration num"
                    >
                      {{ view.command.durationSec }} 秒
                    </span>
                  </div>
                  <p class="hist-sub">
                    {{ view.command.source === 'AUTO' ? '自动联动' : '人工下发' }}
                    <span class="meta-sep">·</span>
                    <span class="num">{{ formatShortDateTime(view.command.createdAt) }}</span>
                    <span class="meta-sep">·</span>
                    <span class="mono" :title="view.command.id">#{{ shortId(view.command.id, 6) }}</span>
                  </p>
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

            <div class="hist-times">
              <span v-if="view.command.ackedAt" class="num">
                回执 {{ formatShortDateTime(view.command.ackedAt) }}
              </span>
              <span v-if="view.command.finishedAt" class="num">
                完成 {{ formatShortDateTime(view.command.finishedAt) }}
              </span>
              <span v-if="view.expectedText" class="hist-expected num">
                <Clock3 :size="12" aria-hidden="true" />
                {{ view.expectedText }}
              </span>
              <span
                v-if="view.command.status === 'PENDING' || view.command.status === 'SENT'"
                class="hist-waiting"
              >
                等待设备回执…
              </span>
            </div>

            <div
              v-if="view.command.status === 'FAILED' || view.command.status === 'TIMEOUT'"
              class="hist-failure"
            >
              <AlertCircle :size="14" aria-hidden="true" />
              <span>失败原因：{{ view.failureText }}</span>
              <code v-if="view.command.failureReason" class="code-chip" :title="view.command.failureReason">
                {{ view.command.failureReason }}
              </code>
            </div>

            <p
              v-if="view.command.status === 'ACKED' && view.command.action === 'SPRAY_ON'"
              class="hist-note"
            >
              “已接受”仅表示设备收到命令，实际喷淋状态以执行器状态为准。
            </p>
          </article>
        </div>

        <EmptyState
          v-else-if="!detailLoading && !syncing && !commandsError"
          title="暂无喷淋命令"
          description="可手动开始喷淋或立即停止；扬尘报警也会自动创建联动命令。"
          :icon="Droplets"
          compact
        />

        <div v-if="commands.length < commandsTotal" class="load-more-row">
          <button
            type="button"
            class="btn btn--secondary btn--sm"
            :disabled="commandsLoadingMore"
            @click="loadMoreCommands"
          >
            <LoaderCircle v-if="commandsLoadingMore" :size="14" class="spin" aria-hidden="true" />
            {{ commandsLoadingMore ? '加载中…' : `加载更多（剩余 ${commandsTotal - commands.length} 条）` }}
          </button>
        </div>
      </section>

      <!-- Camera hint -->
      <section v-if="isCamera" class="detail-section">
        <div class="inline-alert inline-alert--info camera-hint">
          <Cctv :size="17" aria-hidden="true" />
          <div>
            <strong>实时画面请在视频监控页面查看</strong>
            <p>摄像头通过 RTMP 推流并在平台内以 HLS 播放，推流密钥不会在页面中展示。</p>
            <RouterLink to="/video" class="btn btn--secondary btn--sm camera-link">前往视频监控</RouterLink>
          </div>
        </div>
        <dl class="fact-grid fact-grid--plain">
          <div>
            <dt>最后活跃时间</dt>
            <dd class="num">{{ device.lastActiveAt ? formatDateTime(device.lastActiveAt) : '—' }}</dd>
          </div>
          <div>
            <dt>点播说明</dt>
            <dd>仅在摄像头在线且推流正常时可播放 HLS 直播。</dd>
          </div>
        </dl>
      </section>
    </div>
  </BaseDrawer>
</template>

<style scoped>
.drawer-skeleton {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.sk-block--facts {
  height: 142px;
}

.sk-block--chart {
  height: 260px;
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

/* Header */
.dev-head {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  min-width: 0;
}

.dev-head-icon {
  display: grid;
  place-items: center;
  width: 42px;
  height: 42px;
  flex: none;
  border: 1px solid var(--border-default);
  border-radius: 11px;
  background: rgba(143, 173, 205, 0.08);
  color: var(--text-secondary);
}

.dev-head-icon--env_sensor {
  color: var(--amber-text);
  border-color: var(--amber-border);
  background: var(--amber-soft);
}

.dev-head-icon--sprinkler {
  color: var(--teal-text);
  border-color: var(--teal-border);
  background: var(--teal-soft);
}

.dev-head-icon--camera {
  color: var(--blue-text);
  border-color: var(--blue-border);
  background: var(--blue-soft);
}

.dev-head-copy {
  min-width: 0;
  flex: 1;
}

.dev-head-badges {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  margin-bottom: 6px;
}

.dev-type-label {
  color: var(--text-muted);
  font-size: 12px;
}

.dev-title {
  color: var(--text-primary);
  font-size: 19px;
  font-weight: 650;
  line-height: 1.35;
  letter-spacing: -0.01em;
  overflow-wrap: anywhere;
}

.dev-id {
  margin-top: 3px;
  color: var(--text-muted);
  font-size: 11px;
  overflow-wrap: anywhere;
}

.sync-hint {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--text-muted);
  font-size: 11.5px;
}

/* Overview */
.overview-box {
  padding: 14px 16px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: rgba(8, 19, 33, 0.45);
}

.fact-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 11px 18px;
}

.fact-grid--plain {
  padding: 14px 16px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: rgba(8, 19, 33, 0.35);
}

.fact-grid dt {
  color: var(--text-muted);
  font-size: 11.5px;
  line-height: 1.4;
}

.fact-grid dd {
  margin-top: 2px;
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 500;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.fact-icon {
  display: inline;
  vertical-align: -2px;
  margin-right: 3px;
  color: var(--text-muted);
}

/* Sections */
.detail-section {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding-top: 16px;
  border-top: 1px solid var(--border-subtle);
}

.section-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.section-head--row {
  align-items: flex-start;
}

.section-head h3 {
  display: flex;
  align-items: center;
  gap: 6px;
  color: var(--text-primary);
  font-size: 14px;
  font-weight: 650;
  line-height: 1.4;
}

.section-head h3 svg {
  color: var(--amber);
}

.section-head p {
  margin-top: 3px;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.55;
}

/* Actuator */
.actuator-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 14px 16px;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-md);
  background: rgba(8, 19, 33, 0.55);
}

.actuator-banner.is-spraying {
  border-color: var(--teal-border);
  background:
    radial-gradient(260px 140px at 100% 0%, rgba(45, 212, 191, 0.16), transparent 70%),
    rgba(9, 31, 38, 0.72);
}

.actuator-main {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  min-width: 0;
}

.actuator-icon {
  display: grid;
  place-items: center;
  width: 38px;
  height: 38px;
  flex: none;
  border: 1px solid var(--border-default);
  border-radius: 10px;
  background: rgba(143, 173, 205, 0.08);
  color: var(--text-muted);
}

.actuator-banner.is-spraying .actuator-icon {
  border-color: var(--teal-border);
  background: var(--teal-soft);
  color: var(--teal-text);
}

.actuator-eyebrow {
  color: var(--text-muted);
  font-size: 11px;
  line-height: 1.4;
}

.actuator-state {
  margin-top: 1px;
  color: var(--text-primary);
  font-size: 19px;
  font-weight: 700;
  line-height: 1.3;
  letter-spacing: -0.01em;
}

.actuator-banner.is-spraying .actuator-state {
  color: var(--teal-text);
}

.actuator-sub {
  margin-top: 3px;
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.actuator-time {
  color: var(--text-muted);
  font-size: 11px;
  white-space: nowrap;
}

/* Spray controls */
.spray-control {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  padding: 14px 15px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: rgba(8, 19, 33, 0.4);
}

.duration-block {
  flex: 1 1 260px;
  min-width: 0;
}

.duration-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 6px;
}

.duration-input {
  width: 132px;
}

.duration-input .input {
  min-height: 36px;
  padding-right: 40px;
  font-variant-numeric: tabular-nums;
}

.quick-durations {
  display: inline-flex;
  gap: 4px;
}

.quick-btn {
  min-height: 34px;
  padding: 0 9px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-xs);
  background: rgba(143, 173, 205, 0.05);
  color: var(--text-muted);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  transition:
    border-color var(--speed-fast) ease,
    background-color var(--speed-fast) ease,
    color var(--speed-fast) ease;
}

.quick-btn:hover:not(:disabled) {
  color: var(--text-primary);
  border-color: var(--border-default);
}

.quick-btn.is-active {
  border-color: var(--amber-border);
  background: var(--amber-soft);
  color: var(--amber-text);
  font-weight: 600;
}

.quick-btn:disabled {
  opacity: 0.5;
}

.spray-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.command-feedback {
  align-items: flex-start;
}

.feedback-copy strong {
  display: block;
  color: inherit;
  font-size: 12.5px;
  font-weight: 650;
}

.feedback-copy p {
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.55;
}

/* Latest */
.latest-panel {
  display: grid;
  grid-template-columns: minmax(0, 0.9fr) minmax(0, 1.35fr);
  gap: 16px;
  padding: 14px 16px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: rgba(8, 19, 33, 0.45);
}

.mini-label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--text-muted);
  font-size: 11px;
  line-height: 1.4;
}

.latest-pm {
  margin-top: 3px;
  color: var(--amber-text);
  font-size: 30px;
  font-weight: 700;
  line-height: 1.15;
  letter-spacing: -0.02em;
}

.latest-pm small {
  color: var(--text-muted);
  font-size: 11.5px;
  font-weight: 450;
  letter-spacing: 0;
}

.latest-time {
  margin-top: 5px;
  color: var(--text-muted);
  font-size: 10.5px;
  line-height: 1.45;
}

.latest-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 11px 14px;
  align-content: center;
}

.latest-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.latest-value {
  color: var(--text-primary);
  font-size: 15px;
  font-weight: 600;
  line-height: 1.35;
  white-space: nowrap;
}

.latest-value small {
  color: var(--text-muted);
  font-size: 10.5px;
  font-weight: 450;
}

.inline-loading {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 10px 0;
  color: var(--text-muted);
  font-size: 12.5px;
}

/* Chart toolbar */
.chart-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 10px;
}

.toolbar-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  flex: 1 1 122px;
  min-width: 0;
}

.toolbar-field > span {
  color: var(--text-muted);
  font-size: 11.5px;
  font-weight: 500;
}

.toolbar-field .select {
  min-height: 32px;
  padding-top: 4px;
  padding-bottom: 4px;
  font-size: 12.5px;
}

.toolbar-field--interval {
  flex: 0 0 auto;
}

/* Command history */
.history-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.history-item {
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 11px 13px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: rgba(8, 19, 33, 0.42);
}

.history-item--failed,
.history-item--timeout {
  border-color: rgba(255, 95, 84, 0.28);
}

.hist-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.hist-title-wrap {
  display: flex;
  align-items: flex-start;
  gap: 9px;
  min-width: 0;
}

.hist-icon {
  display: grid;
  place-items: center;
  width: 27px;
  height: 27px;
  flex: none;
  border: 1px solid var(--border-default);
  border-radius: 7px;
  background: rgba(143, 173, 205, 0.07);
  color: var(--text-secondary);
}

.hist-icon.is-on {
  border-color: var(--teal-border);
  background: var(--teal-soft);
  color: var(--teal-text);
}

.hist-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.hist-title {
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 600;
  line-height: 1.4;
}

.hist-duration {
  padding: 1px 5px;
  border: 1px solid var(--border-subtle);
  border-radius: 4px;
  background: rgba(143, 173, 205, 0.08);
  color: var(--text-secondary);
  font-size: 10.5px;
}

.hist-sub {
  margin-top: 2px;
  color: var(--text-muted);
  font-size: 11px;
  line-height: 1.45;
}

.meta-sep {
  margin: 0 4px;
  color: var(--text-faint);
}

.hist-times {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px 12px;
  padding-left: 36px;
  color: var(--text-muted);
  font-size: 11.5px;
  line-height: 1.45;
}

.hist-expected {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--amber-text);
}

.hist-waiting {
  color: var(--blue-text);
}

.hist-failure {
  display: flex;
  align-items: flex-start;
  flex-wrap: wrap;
  gap: 5px 7px;
  margin-left: 36px;
  padding: 7px 9px;
  border: 1px solid var(--red-border);
  border-radius: var(--radius-sm);
  background: var(--red-soft);
  color: var(--red-text);
  font-size: 12px;
  line-height: 1.5;
}

.hist-failure svg {
  flex: none;
  margin-top: 1px;
}

.hist-note {
  padding-left: 36px;
  color: var(--text-muted);
  font-size: 11.5px;
  line-height: 1.5;
}

.load-more-row {
  display: flex;
  justify-content: center;
  padding-top: 2px;
}

.camera-hint {
  align-items: flex-start;
  padding: 14px;
}

.camera-hint strong {
  display: block;
  font-size: 13px;
}

.camera-hint p {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-secondary);
}

.camera-link {
  margin-top: 10px;
  width: fit-content;
}

@media (max-width: 600px) {
  .fact-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .latest-panel {
    grid-template-columns: minmax(0, 1fr);
  }

  .spray-actions {
    width: 100%;
  }

  .spray-actions .btn {
    flex: 1;
  }

  .hist-times,
  .hist-note {
    padding-left: 0;
  }

  .hist-failure {
    margin-left: 0;
  }
}
</style>
