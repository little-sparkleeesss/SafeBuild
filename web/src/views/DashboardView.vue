<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import {
  Activity,
  BellOff,
  BellRing,
  ChartLine,
  Clock3,
  Droplets,
  MapPinned,
  PowerOff,
  RefreshCw,
  TriangleAlert,
  WifiOff,
} from 'lucide-vue-next'
import {
  getDashboardOverview,
  getLatestTelemetry,
  getTelemetryHistory,
  listAlarms,
  listDevices,
  listMonitoringPoints,
} from '@/api'
import type {
  Alarm,
  DashboardPoint,
  DashboardSprinkler,
  Device,
  LatestTelemetry,
  MetricKey,
  MonitoringPoint,
  PointDeviceSummary,
  TelemetryInterval,
  TelemetrySample,
  WsActuatorStateData,
  WsDeviceStatusData,
  WsTelemetryData,
} from '@/api/types'
import { getErrorMessage } from '@/api/http'
import TelemetryChart from '@/components/charts/TelemetryChart.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import PageHeader from '@/components/ui/PageHeader.vue'
import SegmentedControl from '@/components/ui/SegmentedControl.vue'
import StatusBadge from '@/components/ui/StatusBadge.vue'
import { monitorState, subscribeMonitorEvent } from '@/composables/useMonitorSocket'
import { useResync } from '@/composables/useSync'
import { toast } from '@/composables/useToast'
import {
  METRICS,
  alarmLevelLabel,
  alarmLevelTone,
  alarmStatusLabel,
  alarmStatusTone,
  alarmTypeLabel,
  deviceStatusLabel,
  deviceStatusTone,
  formatClock,
  formatCoordinate,
  formatMetricValue,
  formatPercent,
  formatShortDateTime,
} from '@/utils/format'

type RangeKey = '15m' | '1h' | '6h' | '24h' | '7d'

interface RangeOption {
  key: RangeKey
  label: string
  ms: number
}

const RANGE_OPTIONS: RangeOption[] = [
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

const SECONDARY_METRICS = METRICS.filter((item) => item.key !== 'pm10')

const router = useRouter()

/* ---------- Snapshot state ---------- */
const loading = ref(true)
const loadError = ref('')
const partialWarning = ref('')
const refreshing = ref(false)
const lastLoadedAt = ref<number | null>(null)

const points = ref<DashboardPoint[]>([])
const pointCatalog = ref<MonitoringPoint[]>([])
const devices = ref<Device[]>([])
const deviceSummary = ref<PointDeviceSummary>({ total: 0, online: 0, offline: 0, disabled: 0 })
const activeAlarmCount = ref(0)
const recentAlarms = ref<Alarm[]>([])
const sprinklers = ref<DashboardSprinkler[]>([])

let snapshotSeq = 0
let snapshotTimer: ReturnType<typeof setTimeout> | null = null

/* ---------- Chart state ---------- */
const selectedPointId = ref('')
const selectedDeviceId = ref('')
const selectedMetric = ref<MetricKey>('pm10')
const selectedInterval = ref<TelemetryInterval>('raw')
const selectedRangeKey = ref<RangeKey>('1h')

const chartPoints = ref<TelemetrySample[]>([])
const chartLoading = ref(false)
const chartError = ref<string | null>(null)
const chartFrom = ref<number | undefined>(undefined)
const chartTo = ref<number | undefined>(undefined)
const chartLoadedKey = ref('')

let chartSeq = 0
let aggTimer: ReturnType<typeof setTimeout> | null = null

/* ---------- Computed ---------- */
const onlineRate = computed(() => formatPercent(deviceSummary.value.online, deviceSummary.value.total))
const sprayingCount = computed(
  () => sprinklers.value.filter((item) => item.actuatorState === 'SPRAYING').length,
)

const selectedRange = computed(
  () => RANGE_OPTIONS.find((item) => item.key === selectedRangeKey.value) ?? RANGE_OPTIONS[1],
)
const chartRangeMs = computed(() => selectedRange.value?.ms ?? 3_600_000)

const chartDeviceOptions = computed(() =>
  devices.value
    .filter((device) => device.type === 'ENV_SENSOR' && device.pointId === selectedPointId.value)
    .sort((a, b) => a.name.localeCompare(b.name, 'zh-CN')),
)

const selectedDevice = computed(
  () => devices.value.find((device) => device.id === selectedDeviceId.value) ?? null,
)

const chartKey = computed(() =>
  [
    selectedDeviceId.value,
    selectedMetric.value,
    selectedInterval.value,
    selectedRangeKey.value,
  ].join('|'),
)

const chartEmptyTitle = computed(() => {
  if (pointCatalog.value.length === 0) return '暂无监测点'
  if (!selectedPointId.value) return '请选择监测点'
  if (chartDeviceOptions.value.length === 0) return '该监测点暂无环境传感器'
  return '暂无遥测数据'
})

const chartEmptyDescription = computed(() => {
  if (pointCatalog.value.length === 0) return '管理员可在监测点管理中创建点位，并绑定环境传感器。'
  if (chartDeviceOptions.value.length === 0) return '请在设备管理中为该点位添加环境传感器，或切换其他监测点。'
  return `所选时间范围（${selectedRange.value?.label ?? '近 1 小时'}）内暂无上报数据。`
})

/* ---------- Helpers ---------- */
function summarizeDevices(list: Device[]): PointDeviceSummary {
  return {
    total: list.length,
    online: list.filter((item) => item.status === 'ONLINE').length,
    offline: list.filter((item) => item.status === 'OFFLINE').length,
    disabled: list.filter((item) => item.status === 'DISABLED').length,
  }
}

function sortAlarms(list: Alarm[]): Alarm[] {
  return [...list].sort((a, b) => b.triggeredAt - a.triggeredAt)
}

function syncChartDevice(): void {
  const envs = devices.value.filter(
    (device) => device.type === 'ENV_SENSOR' && device.pointId === selectedPointId.value,
  )
  if (!envs.some((device) => device.id === selectedDeviceId.value)) {
    selectedDeviceId.value = envs[0]?.id ?? ''
  }
}

function ensureSelections(): void {
  const ids = new Set(pointCatalog.value.map((item) => item.id))
  if (!selectedPointId.value || !ids.has(selectedPointId.value)) {
    const envPointId = devices.value.find((device) => device.type === 'ENV_SENSOR')?.pointId
    selectedPointId.value =
      envPointId && ids.has(envPointId) ? envPointId : (pointCatalog.value[0]?.id ?? '')
  }
  syncChartDevice()
}

watch(selectedPointId, syncChartDevice)

watch([selectedDeviceId, selectedMetric, selectedInterval, selectedRangeKey], () => {
  void loadTelemetry()
})

/* ---------- Data loading ---------- */
async function loadAll(options: { silent?: boolean } = {}): Promise<void> {
  const silent = options.silent === true
  const seq = ++snapshotSeq
  if (!silent) {
    loading.value = true
    loadError.value = ''
  }

  try {
    const [ovRes, ptsRes, devRes, latestRes, alarmsRes] = await Promise.allSettled([
      getDashboardOverview(),
      listMonitoringPoints({ page: 1, size: 100 }),
      listDevices({ page: 1, size: 100 }),
      getLatestTelemetry(),
      listAlarms({ page: 1, size: 8 }),
    ])
    if (seq !== snapshotSeq) return

    const overview = ovRes.status === 'fulfilled' ? ovRes.value : null

    if (!overview && ptsRes.status === 'rejected') {
      const reason = ovRes.status === 'rejected' ? getErrorMessage(ovRes.reason) : '加载看板数据失败'
      if (silent) {
        partialWarning.value = `${reason}，当前展示上次同步数据。`
      } else {
        loadError.value = reason
      }
      return
    }

    const catalogItems = ptsRes.status === 'fulfilled' ? (ptsRes.value.items ?? []) : []
    const deviceItems = devRes.status === 'fulfilled' ? (devRes.value.items ?? []) : []
    const latestItems = latestRes.status === 'fulfilled' ? (latestRes.value.items ?? []) : []
    const alarmItems = alarmsRes.status === 'fulfilled' ? (alarmsRes.value.items ?? []) : []

    const overviewCatalog: MonitoringPoint[] = overview
      ? overview.points.map((point) => ({
          id: point.id,
          name: point.name,
          description: point.description,
          x: point.x,
          y: point.y,
          z: point.z,
          deviceCount: point.deviceSummary.total,
        }))
      : []

    pointCatalog.value = catalogItems.length > 0 ? catalogItems : overviewCatalog
    devices.value = deviceItems

    if (overview) {
      const latestByPoint = new Map<string, LatestTelemetry>()
      for (const item of latestItems) latestByPoint.set(item.pointId, item)

      points.value = overview.points.map((point) => ({
        ...point,
        description:
          point.description ??
          pointCatalog.value.find((entry) => entry.id === point.id)?.description ??
          null,
        latest: latestByPoint.get(point.id) ?? point.latest ?? null,
      }))
      deviceSummary.value = overview.deviceSummary
      activeAlarmCount.value = overview.activeAlarmCount
      sprinklers.value = overview.sprinklers ?? []

      const recentSource =
        alarmsRes.status === 'fulfilled' ? alarmItems : (overview.recentAlarms ?? [])
      recentAlarms.value = sortAlarms(recentSource).slice(0, 6)
      partialWarning.value =
        devRes.status === 'rejected' && deviceItems.length === 0
          ? '设备列表加载失败，趋势图暂不可选设备。'
          : ''
    } else {
      const latestByPoint = new Map<string, LatestTelemetry>()
      for (const item of latestItems) latestByPoint.set(item.pointId, item)

      const fallbackPoints: DashboardPoint[] = pointCatalog.value.map((point) => {
        const pointDevices = deviceItems.filter((device) => device.pointId === point.id)
        return {
          id: point.id,
          name: point.name,
          description: point.description ?? null,
          x: point.x,
          y: point.y,
          z: point.z,
          latest: latestByPoint.get(point.id) ?? null,
          activeAlarmCount: 0,
          deviceSummary: summarizeDevices(pointDevices),
        }
      })

      const activeFromAlarms = alarmItems.filter(
        (alarm) => alarm.status === 'OPEN' || alarm.status === 'ACKNOWLEDGED',
      )
      for (const alarm of activeFromAlarms) {
        const target = fallbackPoints.find((point) => point.id === alarm.pointId)
        if (target) target.activeAlarmCount += 1
      }

      points.value = fallbackPoints
      deviceSummary.value = summarizeDevices(deviceItems)
      activeAlarmCount.value = activeFromAlarms.length
      sprinklers.value = deviceItems
        .filter((device) => device.type === 'SPRINKLER')
        .map((device) => ({
          deviceId: device.id,
          name: device.name,
          pointId: device.pointId,
          pointName:
            device.pointName ??
            pointCatalog.value.find((entry) => entry.id === device.pointId)?.name ??
            '未知点位',
          status: device.status,
          online: device.status === 'ONLINE',
          actuatorState: device.actuatorState ?? null,
          actuatorStateAt: device.actuatorStateAt ?? null,
        }))
      recentAlarms.value = sortAlarms(alarmItems).slice(0, 6)
      partialWarning.value = '总览聚合接口暂不可用，当前展示基础快照，部分统计可能不完整。'
    }

    lastLoadedAt.value = Date.now()
    ensureSelections()
  } catch (error) {
    if (seq !== snapshotSeq) return
    const message = getErrorMessage(error, '加载看板数据失败')
    if (silent) {
      partialWarning.value = `${message}，当前展示上次同步数据。`
    } else {
      loadError.value = message
    }
  } finally {
    if (seq === snapshotSeq && !silent) {
      loading.value = false
    }
  }
}

async function loadTelemetry(options: { silent?: boolean } = {}): Promise<void> {
  const silent = options.silent === true
  const deviceId = selectedDeviceId.value
  const metric = selectedMetric.value
  const interval = selectedInterval.value
  const rangeKey = selectedRangeKey.value

  if (aggTimer) {
    clearTimeout(aggTimer)
    aggTimer = null
  }

  if (!deviceId) {
    chartSeq += 1
    chartPoints.value = []
    chartError.value = null
    chartLoading.value = false
    chartLoadedKey.value = ''
    chartFrom.value = undefined
    chartTo.value = undefined
    return
  }

  const currentKey = `${deviceId}|${metric}|${interval}|${rangeKey}`
  const seq = ++chartSeq
  const rangeMs = RANGE_OPTIONS.find((item) => item.key === rangeKey)?.ms ?? 3_600_000
  const to = Date.now()
  const from = to - rangeMs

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
    chartLoadedKey.value = currentKey
  } catch (error) {
    if (seq !== chartSeq) return
    chartError.value = getErrorMessage(error, '遥测趋势加载失败')
    chartLoadedKey.value = ''
  } finally {
    if (seq === chartSeq) {
      chartLoading.value = false
    }
  }
}

async function refreshAll(): Promise<void> {
  if (refreshing.value) return
  refreshing.value = true
  try {
    await loadAll({ silent: true })
    await loadTelemetry({ silent: true })
  } finally {
    refreshing.value = false
  }
}

function scheduleAggregatedRefresh(): void {
  if (aggTimer) clearTimeout(aggTimer)
  aggTimer = setTimeout(() => {
    aggTimer = null
    if (chartLoadedKey.value === chartKey.value && selectedInterval.value !== 'raw') {
      void loadTelemetry({ silent: true })
    }
  }, 1800)
}

function scheduleSnapshotRefresh(): void {
  if (snapshotTimer) clearTimeout(snapshotTimer)
  snapshotTimer = setTimeout(() => {
    snapshotTimer = null
    void loadAll({ silent: true })
  }, 450)
}

useResync(refreshAll)

/* ---------- Realtime events ---------- */
function handleTelemetry(data: WsTelemetryData): void {
  if (!data || typeof data !== 'object' || !data.deviceId || !data.metrics) return

  const latest: LatestTelemetry = {
    pointId: data.pointId,
    deviceId: data.deviceId,
    ts: data.ts,
    receivedAt: data.receivedAt,
    metrics: { ...data.metrics },
  }
  const target = points.value.find((point) => point.id === data.pointId)
  if (target) target.latest = latest

  if (!selectedDeviceId.value || data.deviceId !== selectedDeviceId.value) return
  if (chartLoadedKey.value !== chartKey.value) return

  if (selectedInterval.value === 'raw') {
    const value = data.metrics[selectedMetric.value]
    if (typeof value !== 'number' || !Number.isFinite(value)) return
    const now = Date.now()
    const rangeMs = chartRangeMs.value
    const start = now - rangeMs
    if (!Number.isFinite(data.ts) || data.ts < start || data.ts > now + 300_000) return

    const next = chartPoints.value.filter((point) => point.ts !== data.ts)
    next.push({ ts: data.ts, value })
    next.sort((a, b) => a.ts - b.ts)
    let trimmed = next.filter((point) => point.ts >= start)
    if (trimmed.length > 5000) trimmed = trimmed.slice(trimmed.length - 5000)
    chartPoints.value = trimmed
    chartFrom.value = start
    chartTo.value = Math.max(now, data.ts)
  } else {
    scheduleAggregatedRefresh()
  }
}

function handleDeviceStatus(data: WsDeviceStatusData): void {
  if (!data || typeof data !== 'object' || !data.deviceId) return

  const deviceIndex = devices.value.findIndex((device) => device.id === data.deviceId)
  if (deviceIndex !== -1) {
    const prev = devices.value[deviceIndex]
    if (prev) {
      devices.value[deviceIndex] = {
        ...prev,
        name: data.name || prev.name,
        pointId: data.pointId || prev.pointId,
        enabled: data.enabled,
        status: data.status,
        actuatorState:
          data.actuatorState !== undefined ? data.actuatorState : prev.actuatorState,
      }
    }
  }

  const sprinklerIndex = sprinklers.value.findIndex((item) => item.deviceId === data.deviceId)
  if (sprinklerIndex !== -1) {
    const prev = sprinklers.value[sprinklerIndex]
    if (prev) {
      const actuatorChanged =
        data.actuatorState !== undefined && data.actuatorState !== prev.actuatorState
      sprinklers.value[sprinklerIndex] = {
        ...prev,
        name: data.name || prev.name,
        pointId: data.pointId || prev.pointId,
        status: data.status,
        online: data.status === 'ONLINE',
        actuatorState:
          data.actuatorState !== undefined ? data.actuatorState : prev.actuatorState,
        actuatorStateAt: actuatorChanged ? Date.now() : prev.actuatorStateAt,
      }
    }
  }

  scheduleSnapshotRefresh()
}

function handleActuatorState(data: WsActuatorStateData): void {
  if (!data || typeof data !== 'object' || !data.deviceId) return

  const sprinkler = sprinklers.value.find((item) => item.deviceId === data.deviceId)
  if (sprinkler) {
    sprinkler.actuatorState = data.state
    sprinkler.actuatorStateAt = data.at
  } else {
    scheduleSnapshotRefresh()
  }

  const device = devices.value.find((item) => item.id === data.deviceId)
  if (device) {
    device.actuatorState = data.state
    device.actuatorStateAt = data.at
  }
}

function handleAlarmCreated(alarm: Alarm): void {
  if (!alarm || typeof alarm !== 'object' || !alarm.id) return

  const active = alarm.status === 'OPEN' || alarm.status === 'ACKNOWLEDGED'
  if (active) {
    activeAlarmCount.value += 1
    const target = points.value.find((point) => point.id === alarm.pointId)
    if (target) target.activeAlarmCount += 1
  }
  recentAlarms.value = sortAlarms([
    alarm,
    ...recentAlarms.value.filter((item) => item.id !== alarm.id),
  ]).slice(0, 6)

  toast.warning(
    `${alarmTypeLabel(alarm.type)} · ${alarmLevelLabel(alarm.level)}（${alarm.pointName || '未知点位'}）`,
    '收到新报警',
  )
  scheduleSnapshotRefresh()
}

function handleAlarmUpdated(alarm: Alarm): void {
  if (!alarm || typeof alarm !== 'object' || !alarm.id) return

  const index = recentAlarms.value.findIndex((item) => item.id === alarm.id)
  if (index !== -1) {
    const prev = recentAlarms.value[index]
    if (prev) {
      const wasActive = prev.status === 'OPEN' || prev.status === 'ACKNOWLEDGED'
      const isActive = alarm.status === 'OPEN' || alarm.status === 'ACKNOWLEDGED'
      if (wasActive !== isActive) {
        const delta = isActive ? 1 : -1
        activeAlarmCount.value = Math.max(0, activeAlarmCount.value + delta)
        const target = points.value.find((point) => point.id === alarm.pointId)
        if (target) target.activeAlarmCount = Math.max(0, target.activeAlarmCount + delta)
      }
      recentAlarms.value[index] = { ...prev, ...alarm }
    }
  }
  scheduleSnapshotRefresh()
}

const unsubscribers: Array<() => void> = []

onMounted(() => {
  unsubscribers.push(
    subscribeMonitorEvent('TELEMETRY_UPDATED', handleTelemetry),
    subscribeMonitorEvent('DEVICE_STATUS_CHANGED', handleDeviceStatus),
    subscribeMonitorEvent('ACTUATOR_STATE_CHANGED', handleActuatorState),
    subscribeMonitorEvent('ALARM_CREATED', handleAlarmCreated),
    subscribeMonitorEvent('ALARM_UPDATED', handleAlarmUpdated),
  )
  void loadAll()
})

onBeforeUnmount(() => {
  for (const unsubscribe of unsubscribers) unsubscribe()
  unsubscribers.length = 0
  if (aggTimer) {
    clearTimeout(aggTimer)
    aggTimer = null
  }
  if (snapshotTimer) {
    clearTimeout(snapshotTimer)
    snapshotTimer = null
  }
})

/* ---------- UI actions ---------- */
function selectPointFromCard(pointId: string): void {
  selectedPointId.value = pointId
}

function openAlarm(alarmId: string): void {
  void router.push({ name: 'alarms', query: { alarmId } })
}

function goAlarms(): void {
  void router.push({ name: 'alarms' })
}
</script>

<template>
  <div class="dashboard-page">
    <PageHeader
      title="现场态势总览"
      subtitle="汇聚环境遥测、报警与喷淋执行状态，实时掌握单工地安全运行情况。"
    >
      <template #actions>
        <span class="sync-stamp">
          <Clock3 :size="14" aria-hidden="true" />
          {{ lastLoadedAt ? `同步于 ${formatClock(lastLoadedAt)}` : '等待首次同步' }}
        </span>
        <button
          type="button"
          class="btn btn--secondary btn--sm"
          :disabled="loading || refreshing"
          @click="refreshAll()"
        >
          <RefreshCw :size="14" :class="{ spin: loading || refreshing }" aria-hidden="true" />
          刷新
        </button>
      </template>
    </PageHeader>

    <div v-if="partialWarning && !loading" class="inline-alert inline-alert--warning dashboard-warning" role="status">
      <TriangleAlert :size="16" aria-hidden="true" />
      <span>{{ partialWarning }}</span>
    </div>

    <!-- Initial loading skeleton -->
    <div v-if="loading" class="dashboard-skeleton" aria-busy="true" aria-label="正在加载看板数据">
      <div class="sk-kpis">
        <div v-for="n in 4" :key="n" class="card sk-kpi">
          <div class="skeleton sk-line sk-line--sm" />
          <div class="skeleton sk-line sk-line--lg" />
          <div class="skeleton sk-line sk-line--md" />
        </div>
      </div>
      <div class="sk-main">
        <div class="card sk-chart">
          <div class="skeleton sk-line sk-line--md" />
          <div class="skeleton sk-block" />
        </div>
        <div class="sk-side">
          <div class="card sk-side-card">
            <div class="skeleton sk-line sk-line--md" />
            <div class="skeleton sk-block sk-block--sm" />
          </div>
          <div class="card sk-side-card">
            <div class="skeleton sk-line sk-line--md" />
            <div class="skeleton sk-block sk-block--sm" />
          </div>
        </div>
      </div>
    </div>

    <!-- Fatal initial error -->
    <div v-else-if="loadError" class="card">
      <ErrorState :message="loadError" retry-label="重新加载看板" @retry="loadAll()" />
    </div>

    <template v-else>
      <!-- KPI strip -->
      <section class="kpi-grid" aria-label="运行概况">
        <article class="card kpi-card kpi-card--online">
          <div class="kpi-top">
            <span class="kpi-label">在线设备</span>
            <span class="kpi-icon" aria-hidden="true"><Activity :size="18" /></span>
          </div>
          <div class="kpi-value-row">
            <strong class="kpi-value num">{{ deviceSummary.online }}</strong>
            <span class="kpi-total num">/ {{ deviceSummary.total }} 台</span>
          </div>
          <div class="kpi-foot">
            <div
              class="kpi-progress"
              role="progressbar"
              aria-label="设备在线率"
              :aria-valuenow="deviceSummary.online"
              aria-valuemin="0"
              :aria-valuemax="deviceSummary.total"
            >
              <span :style="{ width: onlineRate }" />
            </div>
            <span class="num">{{ onlineRate }} 在线率</span>
          </div>
        </article>

        <article class="card kpi-card kpi-card--offline">
          <div class="kpi-top">
            <span class="kpi-label">离线设备</span>
            <span class="kpi-icon" aria-hidden="true"><WifiOff :size="18" /></span>
          </div>
          <div class="kpi-value-row">
            <strong class="kpi-value num">{{ deviceSummary.offline }}</strong>
            <span class="kpi-total">台</span>
          </div>
          <div class="kpi-foot kpi-foot--text">
            {{ deviceSummary.offline > 0 ? '存在离线设备，请检查连接或模拟器状态' : '当前所有启用设备均在线' }}
          </div>
        </article>

        <article class="card kpi-card kpi-card--disabled">
          <div class="kpi-top">
            <span class="kpi-label">已停用设备</span>
            <span class="kpi-icon" aria-hidden="true"><PowerOff :size="18" /></span>
          </div>
          <div class="kpi-value-row">
            <strong class="kpi-value num">{{ deviceSummary.disabled }}</strong>
            <span class="kpi-total">台</span>
          </div>
          <div class="kpi-foot kpi-foot--text">停用设备不参与在线率统计与命令下发</div>
        </article>

        <RouterLink
          to="/alarms"
          class="card kpi-card kpi-card--alarm"
          :class="{ 'is-alerting': activeAlarmCount > 0 }"
          :aria-label="`活动报警 ${activeAlarmCount} 条，前往报警中心`"
        >
          <div class="kpi-top">
            <span class="kpi-label">活动报警</span>
            <span class="kpi-icon" aria-hidden="true"><BellRing :size="18" /></span>
          </div>
          <div class="kpi-value-row">
            <strong class="kpi-value num">{{ activeAlarmCount }}</strong>
            <span class="kpi-total">条</span>
          </div>
          <div class="kpi-foot kpi-foot--split">
            <span>{{ activeAlarmCount > 0 ? '待确认或处置中，请及时跟进' : '当前无待处理报警' }}</span>
            <span class="kpi-link">报警中心</span>
          </div>
        </RouterLink>
      </section>

      <!-- Trend + side panels -->
      <div class="dashboard-main">
        <section class="card chart-card" aria-label="遥测趋势">
          <div class="card-header chart-card-header">
            <div class="card-heading">
              <h2 class="card-title">
                <ChartLine :size="18" aria-hidden="true" />
                遥测趋势
              </h2>
              <p class="card-subtitle">按监测点与环境传感器查看历史与实时数据，新上报到达后自动滚动更新。</p>
            </div>
            <div class="chart-head-meta">
              <StatusBadge
                v-if="selectedDevice"
                :tone="deviceStatusTone(selectedDevice.status)"
                dot
                :pulse="selectedDevice.status === 'ONLINE'"
              >
                设备{{ deviceStatusLabel(selectedDevice.status) }}
              </StatusBadge>
              <span v-if="monitorState.status === 'connected'" class="live-tag">
                <span class="pulse-dot" aria-hidden="true" />
                实时更新
              </span>
            </div>
          </div>

          <div class="chart-toolbar">
            <label class="toolbar-field">
              <span>监测点</span>
              <select v-model="selectedPointId" class="select select--sm" :disabled="pointCatalog.length === 0">
                <option v-if="pointCatalog.length === 0" value="">暂无监测点</option>
                <option v-for="point in pointCatalog" :key="point.id" :value="point.id">
                  {{ point.name }}
                </option>
              </select>
            </label>

            <label class="toolbar-field">
              <span>环境传感器</span>
              <select
                v-model="selectedDeviceId"
                class="select select--sm"
                :disabled="chartDeviceOptions.length === 0"
              >
                <option v-if="chartDeviceOptions.length === 0" value="">无可选设备</option>
                <option v-for="device in chartDeviceOptions" :key="device.id" :value="device.id">
                  {{ device.name }}
                </option>
              </select>
            </label>

            <label class="toolbar-field">
              <span>指标</span>
              <select v-model="selectedMetric" class="select select--sm">
                <option v-for="metric in METRICS" :key="metric.key" :value="metric.key">
                  {{ metric.label }}
                </option>
              </select>
            </label>

            <div class="toolbar-field toolbar-field--interval">
              <span>聚合粒度</span>
              <SegmentedControl
                v-model="selectedInterval"
                :options="INTERVAL_OPTIONS"
                size="sm"
                aria-label="聚合粒度"
              />
            </div>

            <label class="toolbar-field toolbar-field--range">
              <span>时间范围</span>
              <select v-model="selectedRangeKey" class="select select--sm">
                <option v-for="range in RANGE_OPTIONS" :key="range.key" :value="range.key">
                  {{ range.label }}
                </option>
              </select>
            </label>
          </div>

          <div class="chart-body">
            <TelemetryChart
              :points="chartPoints"
              :metric="selectedMetric"
              :interval="selectedInterval"
              :range-ms="chartRangeMs"
              :from="chartFrom"
              :to="chartTo"
              :loading="chartLoading"
              :error="chartError"
              :empty-title="chartEmptyTitle"
              :empty-description="chartEmptyDescription"
              @retry="loadTelemetry()"
            />
          </div>
        </section>

        <div class="side-col">
          <section class="card recent-card" aria-label="最近报警">
            <div class="card-header card-header--tight">
              <div class="card-heading">
                <h2 class="card-title">
                  <BellRing :size="17" aria-hidden="true" />
                  最近报警
                </h2>
              </div>
              <button type="button" class="link" @click="goAlarms">全部报警</button>
            </div>
            <div v-if="recentAlarms.length > 0" class="recent-list">
              <button
                v-for="alarm in recentAlarms"
                :key="alarm.id"
                type="button"
                class="recent-alarm"
                :class="`recent-alarm--${alarm.level.toLowerCase()}`"
                @click="openAlarm(alarm.id)"
              >
                <div class="alarm-main">
                  <div class="alarm-top">
                    <span class="alarm-type">{{ alarmTypeLabel(alarm.type) }}</span>
                    <StatusBadge
                      :tone="alarmLevelTone(alarm.level)"
                      :dot="alarm.level === 'CRITICAL'"
                      :pulse="alarm.level === 'CRITICAL' && alarm.status !== 'RESOLVED'"
                    >
                      {{ alarmLevelLabel(alarm.level) }}
                    </StatusBadge>
                  </div>
                  <p class="alarm-loc">
                    {{ alarm.pointName || '未知点位' }}
                    <span class="loc-sep">/</span>
                    {{ alarm.deviceName || '未知设备' }}
                  </p>
                </div>
                <div class="alarm-side">
                  <span class="alarm-time num">{{ formatShortDateTime(alarm.triggeredAt) }}</span>
                  <StatusBadge :tone="alarmStatusTone(alarm.status)" dot>
                    {{ alarmStatusLabel(alarm.status) }}
                  </StatusBadge>
                </div>
              </button>
            </div>
            <EmptyState
              v-else
              title="暂无报警记录"
              description="现场运行平稳，新报警会实时出现在这里。"
              :icon="BellOff"
              compact
            />
          </section>

          <section class="card spr-card" aria-label="喷淋执行器状态">
            <div class="card-header card-header--tight">
              <div class="card-heading">
                <h2 class="card-title">
                  <Droplets :size="17" aria-hidden="true" />
                  喷淋执行器
                </h2>
              </div>
              <span class="spr-summary" :class="{ 'is-active': sprayingCount > 0 }">
                {{ sprayingCount }} 台喷淋中
              </span>
            </div>
            <div v-if="sprinklers.length > 0" class="spr-list">
              <div v-for="item in sprinklers" :key="item.deviceId" class="spr-row">
                <div class="spr-main">
                  <p class="spr-name">{{ item.name }}</p>
                  <p class="spr-meta">
                    {{ item.pointName }}
                    <span class="meta-sep">·</span>
                    <span
                      :class="{
                        'text-success': item.status === 'ONLINE',
                        'text-danger': item.status === 'OFFLINE',
                      }"
                    >
                      设备{{ deviceStatusLabel(item.status) }}
                    </span>
                    <template v-if="item.actuatorStateAt">
                      <span class="meta-sep">·</span>
                      {{ formatClock(item.actuatorStateAt) }}
                    </template>
                  </p>
                </div>
                <StatusBadge
                  v-if="item.actuatorState === 'SPRAYING'"
                  tone="spraying"
                  dot
                  pulse
                >
                  <Droplets :size="12" aria-hidden="true" />
                  喷淋中
                </StatusBadge>
                <StatusBadge v-else-if="item.actuatorState === 'IDLE'" tone="neutral" dot>
                  待机
                </StatusBadge>
                <StatusBadge v-else tone="disabled" dot>未上报</StatusBadge>
              </div>
            </div>
            <EmptyState
              v-else
              title="暂无喷淋器"
              description="在设备管理中添加喷淋器后，这里显示真实执行状态。"
              :icon="Droplets"
              compact
            />
          </section>
        </div>
      </div>

      <!-- Point cards -->
      <section class="points-section" aria-label="监测点态势">
        <div class="section-head">
          <div>
            <h2>监测点态势</h2>
            <p>查看各点位最新环境指标与设备情况，点击卡片可切换上方趋势图。</p>
          </div>
          <span class="section-count num">{{ points.length }} 个监测点</span>
        </div>

        <div v-if="points.length > 0" class="points-grid">
          <button
            v-for="point in points"
            :key="point.id"
            type="button"
            class="card point-card"
            :class="{ 'is-selected': point.id === selectedPointId }"
            :aria-pressed="point.id === selectedPointId"
            @click="selectPointFromCard(point.id)"
          >
            <div class="point-head">
              <div class="point-title-wrap">
                <span class="point-badge" :class="{ 'has-alarm': point.activeAlarmCount > 0 }" aria-hidden="true">
                  <MapPinned :size="15" />
                </span>
                <div>
                  <h3>{{ point.name }}</h3>
                  <p class="point-coords mono">
                    X {{ formatCoordinate(point.x) }} · Y {{ formatCoordinate(point.y) }} · Z
                    {{ formatCoordinate(point.z) }} m
                  </p>
                </div>
              </div>
              <StatusBadge
                v-if="point.activeAlarmCount > 0"
                tone="warning"
                dot
                pulse
              >
                活动报警 {{ point.activeAlarmCount }}
              </StatusBadge>
              <span v-else class="point-ok">
                <span class="ok-dot" aria-hidden="true" />
                无活动报警
              </span>
            </div>

            <div v-if="point.latest" class="point-body">
              <div class="point-pm">
                <span class="mini-label">PM10 最新</span>
                <div class="pm-value num">
                  {{ formatMetricValue('pm10', point.latest.metrics.pm10) }}
                  <small>μg/m³</small>
                </div>
                <span class="point-time">上报于 {{ formatClock(point.latest.receivedAt) }}</span>
              </div>
              <div class="point-other">
                <div v-for="metric in SECONDARY_METRICS" :key="metric.key" class="mini-metric">
                  <span class="mini-label">{{ metric.shortLabel }}</span>
                  <span class="mini-val num">
                    {{ formatMetricValue(metric.key, point.latest.metrics[metric.key]) }}
                    <small>{{ metric.unit }}</small>
                  </span>
                </div>
              </div>
            </div>
            <div v-else class="point-empty">
              <Activity :size="15" aria-hidden="true" />
              暂无遥测数据
            </div>

            <div class="point-foot">
              <div class="point-dev-summary">
                <span>设备 <strong class="num">{{ point.deviceSummary.total }}</strong></span>
                <span class="sum-item"><i class="sum-dot sum-dot--online" />在线 {{ point.deviceSummary.online }}</span>
                <span class="sum-item"><i class="sum-dot sum-dot--offline" />离线 {{ point.deviceSummary.offline }}</span>
                <span v-if="point.deviceSummary.disabled > 0" class="sum-item">
                  <i class="sum-dot sum-dot--disabled" />停用 {{ point.deviceSummary.disabled }}
                </span>
              </div>
              <span class="point-select-hint">
                {{ point.id === selectedPointId ? '当前趋势点位' : '查看趋势' }}
              </span>
            </div>
          </button>
        </div>

        <div v-else class="card">
          <EmptyState
            title="暂无监测点"
            description="管理员可在监测点管理中添加现场点位，绑定设备后即可查看看板数据。"
            :icon="MapPinned"
          >
            <RouterLink to="/points" class="btn btn--secondary btn--sm">前往监测点管理</RouterLink>
          </EmptyState>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.dashboard-warning {
  margin-bottom: 16px;
}

.sync-stamp {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--text-muted);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

/* ---------- Skeleton ---------- */
.dashboard-skeleton {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.sk-kpis {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

.sk-kpi {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 18px;
}

.sk-line {
  height: 12px;
}

.sk-line--sm {
  width: 38%;
}

.sk-line--md {
  width: 58%;
}

.sk-line--lg {
  width: 44%;
  height: 32px;
}

.sk-block {
  height: 262px;
  margin-top: 16px;
  border-radius: var(--radius-md);
}

.sk-block--sm {
  height: 112px;
}

.sk-main {
  display: grid;
  grid-template-columns: minmax(0, 1.72fr) minmax(320px, 1fr);
  gap: 18px;
}

.sk-chart,
.sk-side-card {
  padding: 20px;
}

.sk-side {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

/* ---------- KPI cards ---------- */
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
  margin-bottom: 18px;
}

.kpi-card {
  display: flex;
  flex-direction: column;
  padding: 17px 18px 15px;
  color: inherit;
  overflow: hidden;
  transition:
    border-color var(--speed-fast) ease,
    transform var(--speed-fast) ease,
    background-color var(--speed-fast) ease;
}

.kpi-card::before {
  content: "";
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  height: 2px;
  background: var(--border-default);
  opacity: 0.85;
}

.kpi-card--online::before {
  background: linear-gradient(90deg, var(--green), rgba(47, 211, 159, 0.12));
}

.kpi-card--offline::before {
  background: linear-gradient(90deg, var(--red), rgba(255, 95, 84, 0.1));
}

.kpi-card--disabled::before {
  background: linear-gradient(90deg, #708399, rgba(112, 131, 153, 0.1));
}

.kpi-card--alarm::before {
  background: linear-gradient(90deg, var(--amber), rgba(246, 167, 35, 0.1));
}

a.kpi-card:hover {
  border-color: var(--border-default);
  background: var(--bg-surface-raised);
}

.kpi-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.kpi-label {
  color: var(--text-secondary);
  font-size: 12.5px;
  font-weight: 550;
}

.kpi-icon {
  display: grid;
  place-items: center;
  width: 32px;
  height: 32px;
  border-radius: 9px;
  border: 1px solid var(--border-subtle);
  background: rgba(143, 173, 205, 0.07);
  color: var(--text-muted);
}

.kpi-card--online .kpi-icon {
  color: var(--green-text);
  background: var(--green-soft);
  border-color: var(--green-border);
}

.kpi-card--offline .kpi-icon {
  color: var(--red-text);
  background: var(--red-soft);
  border-color: var(--red-border);
}

.kpi-card--disabled .kpi-icon {
  color: var(--slate-badge-text);
  background: var(--slate-badge-soft);
  border-color: var(--slate-badge-border);
}

.kpi-card--alarm .kpi-icon {
  color: var(--amber-text);
  background: var(--amber-soft);
  border-color: var(--amber-border);
}

.kpi-value-row {
  display: flex;
  align-items: baseline;
  gap: 7px;
  margin-top: 10px;
}

.kpi-value {
  color: var(--text-primary);
  font-size: 34px;
  font-weight: 700;
  line-height: 1.08;
  letter-spacing: -0.03em;
}

.kpi-total {
  color: var(--text-muted);
  font-size: 12.5px;
}

.kpi-foot {
  margin-top: 13px;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.45;
}

.kpi-foot--text {
  margin-top: auto;
  padding-top: 13px;
  min-height: 31px;
}

.kpi-foot--split {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.kpi-link {
  color: var(--amber-text);
  font-weight: 550;
  white-space: nowrap;
}

.kpi-progress {
  height: 5px;
  margin-bottom: 8px;
  border-radius: 999px;
  background: rgba(143, 173, 205, 0.13);
  overflow: hidden;
}

.kpi-progress span {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: linear-gradient(90deg, var(--green), var(--teal));
  transition: width 400ms var(--ease-out);
}

.kpi-card--alarm.is-alerting {
  border-color: var(--amber-border);
  background:
    radial-gradient(240px 120px at 100% 0%, rgba(246, 167, 35, 0.13), transparent 72%),
    var(--bg-surface);
}

.kpi-card--alarm.is-alerting .kpi-value {
  color: var(--amber-text);
}

/* ---------- Main grid ---------- */
.dashboard-main {
  display: grid;
  grid-template-columns: minmax(0, 1.72fr) minmax(320px, 1fr);
  gap: 18px;
  align-items: stretch;
  margin-bottom: 22px;
}

.chart-card {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.chart-card-header {
  padding-bottom: 12px;
}

.chart-head-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.live-tag {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--teal-text);
  font-size: 11.5px;
  font-weight: 550;
  white-space: nowrap;
}

.live-tag .pulse-dot {
  color: var(--teal);
}

.chart-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 9px 10px;
  padding: 0 20px 14px;
}

.toolbar-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  flex: 1 1 112px;
  min-width: 0;
}

.toolbar-field > span {
  color: var(--text-muted);
  font-size: 11.5px;
  font-weight: 500;
  line-height: 1.3;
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

.toolbar-field--range {
  flex: 1 1 108px;
  max-width: 132px;
}

.chart-body {
  padding: 0 20px 18px;
  flex: 1;
}

/* ---------- Side column ---------- */
.side-col {
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-width: 0;
}

.recent-card {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
}

.recent-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 0 12px 14px;
  max-height: 296px;
  overflow-y: auto;
}

.recent-alarm {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  width: 100%;
  padding: 10px 10px 10px 13px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: rgba(9, 21, 37, 0.45);
  text-align: left;
  transition:
    border-color var(--speed-fast) ease,
    background-color var(--speed-fast) ease;
}

.recent-alarm::before {
  content: "";
  position: absolute;
  left: 0;
  top: 8px;
  bottom: 8px;
  width: 3px;
  border-radius: 0 3px 3px 0;
  background: var(--border-strong);
}

.recent-alarm--critical::before {
  background: var(--red);
}

.recent-alarm--warning::before {
  background: var(--amber);
}

.recent-alarm:hover {
  border-color: var(--border-default);
  background: rgba(22, 43, 69, 0.7);
}

.alarm-main {
  min-width: 0;
}

.alarm-top {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}

.alarm-type {
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 600;
  line-height: 1.35;
}

.alarm-loc {
  margin-top: 4px;
  color: var(--text-muted);
  font-size: 11.5px;
  line-height: 1.4;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.loc-sep {
  margin: 0 3px;
  color: var(--text-faint);
}

.alarm-side {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 5px;
  flex: none;
}

.alarm-time {
  color: var(--text-muted);
  font-size: 10.5px;
  white-space: nowrap;
}

/* ---------- Sprinklers ---------- */
.spr-card {
  flex: 0 0 auto;
}

.spr-summary {
  display: inline-flex;
  align-items: center;
  min-height: 23px;
  padding: 0 8px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-pill);
  background: rgba(143, 173, 205, 0.07);
  color: var(--text-muted);
  font-size: 11.5px;
  font-weight: 550;
  white-space: nowrap;
}

.spr-summary.is-active {
  color: var(--teal-text);
  border-color: var(--teal-border);
  background: var(--teal-soft);
}

.spr-list {
  display: flex;
  flex-direction: column;
  padding: 0 18px 12px;
}

.spr-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 9px 0;
  border-bottom: 1px solid var(--border-subtle);
}

.spr-row:last-child {
  border-bottom: none;
  padding-bottom: 2px;
}

.spr-main {
  min-width: 0;
}

.spr-name {
  color: var(--text-primary);
  font-size: 12.5px;
  font-weight: 550;
  line-height: 1.4;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.spr-meta {
  margin-top: 2px;
  color: var(--text-muted);
  font-size: 11px;
  line-height: 1.4;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.meta-sep {
  margin: 0 4px;
  color: var(--text-faint);
}

/* ---------- Point section ---------- */
.section-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 14px;
  margin-bottom: 13px;
}

.section-head h2 {
  color: var(--text-primary);
  font-size: 17px;
  font-weight: 650;
  letter-spacing: -0.01em;
  line-height: 1.35;
}

.section-head p {
  margin-top: 3px;
  color: var(--text-muted);
  font-size: 12.5px;
}

.section-count {
  color: var(--text-muted);
  font-size: 12px;
  white-space: nowrap;
}

.points-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(300px, 1fr));
  gap: 16px;
}

.point-card {
  display: flex;
  flex-direction: column;
  width: 100%;
  padding: 16px 17px 13px;
  color: inherit;
  text-align: left;
  font: inherit;
  cursor: pointer;
  transition:
    border-color var(--speed-fast) ease,
    background-color var(--speed-fast) ease,
    box-shadow var(--speed-fast) ease;
}

.point-card:hover {
  border-color: var(--border-default);
  background: var(--bg-surface-raised);
}

.point-card.is-selected {
  border-color: var(--amber-border);
  box-shadow:
    0 0 0 1px rgba(246, 167, 35, 0.18),
    var(--shadow-card);
}

.point-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.point-title-wrap {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  min-width: 0;
}

.point-badge {
  display: grid;
  place-items: center;
  width: 31px;
  height: 31px;
  flex: none;
  border: 1px solid var(--border-default);
  border-radius: 9px;
  background: rgba(143, 173, 205, 0.07);
  color: var(--teal-text);
}

.point-badge.has-alarm {
  border-color: var(--amber-border);
  background: var(--amber-soft);
  color: var(--amber-text);
}

.point-head h3 {
  color: var(--text-primary);
  font-size: 14.5px;
  font-weight: 600;
  line-height: 1.35;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.point-coords {
  margin-top: 3px;
  color: var(--text-muted);
  font-size: 10.5px;
  line-height: 1.4;
  white-space: nowrap;
}

.point-ok {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--text-muted);
  font-size: 11.5px;
  white-space: nowrap;
  padding-top: 3px;
}

.ok-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--green);
}

.point-body {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.2fr);
  gap: 14px;
  margin-top: 14px;
  padding: 12px 0 13px;
  border-top: 1px solid var(--border-subtle);
  border-bottom: 1px solid var(--border-subtle);
}

.point-pm {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.mini-label {
  color: var(--text-muted);
  font-size: 11px;
  line-height: 1.35;
}

.pm-value {
  margin-top: 2px;
  color: var(--amber-text);
  font-size: 27px;
  font-weight: 700;
  line-height: 1.15;
  letter-spacing: -0.02em;
}

.pm-value small {
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 450;
  letter-spacing: 0;
}

.point-time {
  margin-top: 4px;
  color: var(--text-muted);
  font-size: 10.5px;
}

.point-other {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px 12px;
  align-content: center;
}

.mini-metric {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.mini-val {
  margin-top: 1px;
  color: var(--text-primary);
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.35;
  white-space: nowrap;
}

.mini-val small {
  color: var(--text-muted);
  font-size: 10px;
  font-weight: 450;
}

.point-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  min-height: 88px;
  margin-top: 12px;
  border-top: 1px dashed var(--border-subtle);
  border-bottom: 1px dashed var(--border-subtle);
  color: var(--text-muted);
  font-size: 12px;
}

.point-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 11px;
  color: var(--text-muted);
  font-size: 11.5px;
}

.point-dev-summary {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 9px;
}

.point-dev-summary strong {
  color: var(--text-secondary);
  font-weight: 600;
}

.sum-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  white-space: nowrap;
}

.sum-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  display: inline-block;
}

.sum-dot--online {
  background: var(--green);
}

.sum-dot--offline {
  background: var(--red);
}

.sum-dot--disabled {
  background: #8195ad;
}

.point-select-hint {
  color: var(--text-faint);
  font-size: 11px;
  white-space: nowrap;
}

.point-card.is-selected .point-select-hint {
  color: var(--amber-text);
}

/* ---------- Responsive ---------- */
@media (max-width: 1220px) {
  .kpi-grid {
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 12px;
  }

  .kpi-card {
    padding: 15px 14px 13px;
  }

  .kpi-value {
    font-size: 30px;
  }

  .dashboard-main {
    grid-template-columns: minmax(0, 1.55fr) minmax(300px, 1fr);
    gap: 14px;
  }

  .chart-toolbar {
    padding-left: 16px;
    padding-right: 16px;
  }

  .chart-body {
    padding-left: 16px;
    padding-right: 16px;
  }

  .card-header {
    padding-left: 16px;
    padding-right: 16px;
  }
}

@media (max-width: 1040px) {
  .dashboard-main {
    grid-template-columns: minmax(0, 1fr);
  }

  .side-col {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    align-items: start;
  }

  .recent-list {
    max-height: 270px;
  }
}

@media (max-width: 800px) {
  .kpi-grid,
  .sk-kpis {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .side-col {
    grid-template-columns: minmax(0, 1fr);
  }

  .sk-main {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 640px) {
  .chart-toolbar {
    padding: 0 14px 12px;
  }

  .toolbar-field {
    flex: 1 1 calc(50% - 6px);
  }

  .toolbar-field--interval {
    flex: 1 1 100%;
  }

  .toolbar-field--range {
    max-width: none;
  }

  .chart-body {
    padding: 0 12px 14px;
  }

  .chart-card-header {
    flex-direction: column;
    gap: 10px;
  }

  .chart-head-meta {
    justify-content: flex-start;
  }

  .points-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .point-body {
    grid-template-columns: minmax(0, 1fr);
  }

  .point-other {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .point-foot {
    flex-wrap: wrap;
  }

  .section-head {
    align-items: flex-start;
    flex-direction: column;
    gap: 5px;
  }
}

@media (max-width: 420px) {
  .kpi-grid,
  .sk-kpis {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
