<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch, type Component } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import {
  Activity,
  AlertCircle,
  BellRing,
  Boxes,
  Cctv,
  Clock3,
  Droplets,
  Info,
  MapPin,
  MapPinned,
  RefreshCw,
  RotateCcw,
  Thermometer,
  TriangleAlert,
  Wind,
  X,
} from 'lucide-vue-next'
import {
  getDashboardOverview,
  getLatestTelemetry,
  listAlarms,
  listDevices,
  listMonitoringPoints,
} from '@/api'
import type {
  Alarm,
  Device,
  DeviceType,
  LatestTelemetry,
  MonitoringPoint,
  WsActuatorStateData,
  WsDeviceStatusData,
  WsTelemetryData,
} from '@/api/types'
import { getErrorMessage } from '@/api/http'
import EmptyState from '@/components/ui/EmptyState.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import PageHeader from '@/components/ui/PageHeader.vue'
import StatusBadge from '@/components/ui/StatusBadge.vue'
import { subscribeMonitorEvent } from '@/composables/useMonitorSocket'
import { useResync } from '@/composables/useSync'
import { toast } from '@/composables/useToast'
import { SiteScene } from '@/three/SiteScene'
import {
  METRICS,
  alarmLevelLabel,
  alarmLevelTone,
  alarmStatusLabel,
  alarmStatusTone,
  alarmTypeLabel,
  deviceStatusLabel,
  deviceStatusTone,
  deviceTypeLabel,
  formatClock,
  formatCoordinate,
  formatMetricValue,
  formatShortDateTime,
} from '@/utils/format'

const SECONDARY_METRICS = METRICS.filter((metric) => metric.key !== 'pm10')

const router = useRouter()

const points = ref<MonitoringPoint[]>([])
const devices = ref<Device[]>([])
const latestByPoint = ref<Record<string, LatestTelemetry>>({})
const activeAlarms = ref<Alarm[]>([])
const fallbackAlarmCounts = ref<Record<string, number>>({})
const alarmsLoaded = ref(false)

const loading = ref(true)
const loadError = ref('')
const partialWarning = ref('')
const refreshing = ref(false)
const lastLoadedAt = ref<number | null>(null)

const selectedPointId = ref<string | null>(null)
const selectedDeviceId = ref<string | null>(null)

const sceneContainer = ref<HTMLDivElement | null>(null)
const sceneError = ref('')
const sceneReady = ref(false)
let scene: SiteScene | null = null

let loadSeq = 0
let reloadTimer: ReturnType<typeof setTimeout> | null = null

/* ---------- Computed ---------- */
const alarmCounts = computed<Record<string, number>>(() => {
  if (alarmsLoaded.value) {
    const counts: Record<string, number> = {}
    for (const alarm of activeAlarms.value) {
      if (!alarm.pointId) continue
      counts[alarm.pointId] = (counts[alarm.pointId] ?? 0) + 1
    }
    return counts
  }
  return fallbackAlarmCounts.value
})

const activeAlarmTotal = computed(() =>
  Object.values(alarmCounts.value).reduce((sum, count) => sum + count, 0),
)

const onlineCount = computed(
  () => devices.value.filter((device) => device.status === 'ONLINE').length,
)

const selectedPoint = computed(
  () => points.value.find((point) => point.id === selectedPointId.value) ?? null,
)

const selectedPointDevices = computed(() =>
  devices.value.filter((device) => device.pointId === selectedPointId.value),
)

const selectedPointLatest = computed(() =>
  selectedPointId.value ? (latestByPoint.value[selectedPointId.value] ?? null) : null,
)

const selectedPointAlarmCount = computed(() =>
  selectedPointId.value ? (alarmCounts.value[selectedPointId.value] ?? 0) : 0,
)

const selectedPointAlarms = computed(() =>
  activeAlarms.value
    .filter((alarm) => alarm.pointId === selectedPointId.value)
    .sort((a, b) => b.triggeredAt - a.triggeredAt),
)

const selectedPointSprinklerCount = computed(
  () => selectedPointDevices.value.filter((device) => device.type === 'SPRINKLER').length,
)

const isFatalEmpty = computed(
  () => !loading.value && Boolean(loadError.value) && points.value.length === 0,
)

/* ---------- 3D scene ---------- */
function syncScene(): void {
  if (!scene) return
  scene.setData(
    points.value.map((point) => ({
      id: point.id,
      name: point.name,
      description: point.description ?? null,
      x: point.x,
      y: point.y,
      z: point.z,
    })),
    devices.value.map((device) => ({
      id: device.id,
      name: device.name,
      type: device.type,
      pointId: device.pointId,
      enabled: device.enabled,
      status: device.status,
      actuatorState: device.actuatorState ?? null,
    })),
    alarmCounts.value,
  )
  scene.setSelection(selectedPointId.value, selectedDeviceId.value)
}

function initScene(): void {
  if (!sceneContainer.value) return
  if (scene) {
    scene.dispose()
    scene = null
  }
  sceneError.value = ''
  try {
    scene = new SiteScene(sceneContainer.value, {
      onSelect: (pointId, deviceId) => {
        selectedPointId.value = pointId
        selectedDeviceId.value = deviceId
      },
    })
    sceneReady.value = true
    syncScene()
  } catch (error) {
    console.error('[scene] 初始化三维场景失败', error)
    sceneReady.value = false
    sceneError.value =
      '当前浏览器或设备无法初始化 WebGL 三维场景，请使用支持 WebGL 的桌面浏览器（Chrome / Edge），或检查显卡加速设置。'
  }
}

function retryScene(): void {
  if (scene) {
    scene.dispose()
    scene = null
  }
  sceneReady.value = false
  initScene()
}

function clearSelection(): void {
  selectedPointId.value = null
  selectedDeviceId.value = null
  scene?.setSelection(null, null)
}

function resetView(): void {
  scene?.resetView()
}

watch([points, devices, alarmCounts], () => {
  syncScene()
})

watch([selectedPointId, selectedDeviceId], ([pointId, deviceId]) => {
  scene?.setSelection(pointId, deviceId)
})

/* ---------- Data loading ---------- */
async function loadSceneData(options: { silent?: boolean } = {}): Promise<void> {
  const silent = options.silent === true
  const seq = ++loadSeq
  if (!silent) {
    loading.value = true
    loadError.value = ''
  }

  try {
    const [ovRes, ptsRes, devRes, latestRes, openRes, ackRes] = await Promise.allSettled([
      getDashboardOverview(),
      listMonitoringPoints({ page: 1, size: 100 }),
      listDevices({ page: 1, size: 100 }),
      getLatestTelemetry(),
      listAlarms({ status: 'OPEN', page: 1, size: 100 }),
      listAlarms({ status: 'ACKNOWLEDGED', page: 1, size: 100 }),
    ])
    if (seq !== loadSeq) return

    const overview = ovRes.status === 'fulfilled' ? ovRes.value : null

    if (!overview && ptsRes.status === 'rejected') {
      const reason =
        ovRes.status === 'rejected' ? getErrorMessage(ovRes.reason, '加载三维现场失败') : '加载三维现场失败'
      if (silent && (points.value.length > 0 || devices.value.length > 0)) {
        partialWarning.value = `${reason}，当前展示上次同步数据。`
      } else {
        loadError.value = reason
      }
      return
    }

    const catalogItems = ptsRes.status === 'fulfilled' ? (ptsRes.value.items ?? []) : []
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
    points.value = catalogItems.length > 0 ? catalogItems : overviewCatalog

    const deviceItems = devRes.status === 'fulfilled' ? (devRes.value.items ?? []) : []
    devices.value = deviceItems

    const latestMap: Record<string, LatestTelemetry> = {}
    if (latestRes.status === 'fulfilled') {
      for (const item of latestRes.value.items ?? []) {
        latestMap[item.pointId] = item
      }
    }
    if (overview) {
      for (const point of overview.points) {
        if (!latestMap[point.id] && point.latest) {
          latestMap[point.id] = point.latest
        }
      }
    }
    latestByPoint.value = latestMap

    const alarmsOk = openRes.status === 'fulfilled' || ackRes.status === 'fulfilled'
    if (alarmsOk) {
      const map = new Map<string, Alarm>()
      const openItems = openRes.status === 'fulfilled' ? (openRes.value.items ?? []) : []
      const ackItems = ackRes.status === 'fulfilled' ? (ackRes.value.items ?? []) : []
      for (const alarm of [...openItems, ...ackItems]) {
        if (alarm.status === 'OPEN' || alarm.status === 'ACKNOWLEDGED') {
          map.set(alarm.id, alarm)
        }
      }
      activeAlarms.value = [...map.values()].sort((a, b) => b.triggeredAt - a.triggeredAt)
      fallbackAlarmCounts.value = {}
      alarmsLoaded.value = true
    } else {
      activeAlarms.value = []
      alarmsLoaded.value = false
      const fallback: Record<string, number> = {}
      if (overview) {
        for (const point of overview.points) {
          if (point.activeAlarmCount > 0) fallback[point.id] = point.activeAlarmCount
        }
      }
      fallbackAlarmCounts.value = fallback
    }

    if (selectedPointId.value && !points.value.some((point) => point.id === selectedPointId.value)) {
      selectedPointId.value = null
      selectedDeviceId.value = null
    }
    if (selectedDeviceId.value && !devices.value.some((device) => device.id === selectedDeviceId.value)) {
      selectedDeviceId.value = null
    }

    if (!overview) {
      partialWarning.value = '总览聚合接口暂不可用，当前三维现场使用基础快照，报警统计可能不完整。'
    } else if (devRes.status === 'rejected') {
      partialWarning.value = '设备列表加载失败，三维现场暂无法展示设备标记。'
    } else if (!alarmsOk) {
      partialWarning.value = '活动报警列表加载失败，现场暂按总览统计展示报警数量。'
    } else {
      partialWarning.value = ''
    }

    loadError.value = ''
    lastLoadedAt.value = Date.now()
    syncScene()
  } catch (error) {
    if (seq !== loadSeq) return
    const message = getErrorMessage(error, '加载三维现场失败')
    if (silent && (points.value.length > 0 || devices.value.length > 0)) {
      partialWarning.value = `${message}，当前展示上次同步数据。`
    } else {
      loadError.value = message
    }
  } finally {
    if (seq === loadSeq) {
      loading.value = false
    }
  }
}

async function resyncAll(): Promise<void> {
  await loadSceneData({ silent: true })
}

useResync(resyncAll)

async function manualRefresh(): Promise<void> {
  if (refreshing.value) return
  refreshing.value = true
  try {
    await resyncAll()
  } finally {
    refreshing.value = false
  }
}

function retryLoad(): void {
  loading.value = true
  loadError.value = ''
  void loadSceneData()
}

function scheduleReload(delay = 380): void {
  if (reloadTimer) clearTimeout(reloadTimer)
  reloadTimer = setTimeout(() => {
    reloadTimer = null
    void loadSceneData({ silent: true })
  }, delay)
}

/* ---------- Realtime events ---------- */
function handleTelemetry(data: WsTelemetryData): void {
  if (!data || !data.pointId || !data.metrics) return
  latestByPoint.value = {
    ...latestByPoint.value,
    [data.pointId]: {
      pointId: data.pointId,
      deviceId: data.deviceId,
      ts: data.ts,
      receivedAt: data.receivedAt,
      metrics: { ...data.metrics },
    },
  }
}

function handleDeviceStatus(data: WsDeviceStatusData): void {
  if (!data || !data.deviceId) return
  const exists = devices.value.some((device) => device.id === data.deviceId)
  if (!exists) {
    scheduleReload()
    return
  }
  devices.value = devices.value.map((device) => {
    if (device.id !== data.deviceId) return device
    const actuatorChanged =
      data.actuatorState !== undefined && data.actuatorState !== device.actuatorState
    return {
      ...device,
      name: data.name || device.name,
      pointId: data.pointId || device.pointId,
      enabled: data.enabled,
      status: data.status,
      actuatorState:
        data.actuatorState !== undefined ? data.actuatorState : device.actuatorState,
      actuatorStateAt: actuatorChanged ? Date.now() : device.actuatorStateAt,
    }
  })
}

function handleActuatorState(data: WsActuatorStateData): void {
  if (!data || !data.deviceId) return
  const exists = devices.value.some((device) => device.id === data.deviceId)
  if (!exists) {
    scheduleReload()
    return
  }
  devices.value = devices.value.map((device) =>
    device.id === data.deviceId
      ? { ...device, actuatorState: data.state, actuatorStateAt: data.at }
      : device,
  )
}

function handleAlarmCreated(alarm: Alarm): void {
  if (!alarm || !alarm.id) return
  toast.warning(
    `${alarmTypeLabel(alarm.type)} · ${alarmLevelLabel(alarm.level)}（${alarm.pointName || '未知点位'}）`,
    '收到新报警',
  )
  if (!alarmsLoaded.value) {
    scheduleReload(300)
    return
  }
  const map = new Map(activeAlarms.value.map((item) => [item.id, item]))
  if (alarm.status === 'OPEN' || alarm.status === 'ACKNOWLEDGED') {
    map.set(alarm.id, alarm)
  } else {
    map.delete(alarm.id)
  }
  activeAlarms.value = [...map.values()].sort((a, b) => b.triggeredAt - a.triggeredAt)
}

function handleAlarmUpdated(alarm: Alarm): void {
  if (!alarm || !alarm.id) return
  if (!alarmsLoaded.value) {
    scheduleReload(300)
    return
  }
  const map = new Map(activeAlarms.value.map((item) => [item.id, item]))
  if (alarm.status === 'OPEN' || alarm.status === 'ACKNOWLEDGED') {
    map.set(alarm.id, { ...(map.get(alarm.id) ?? alarm), ...alarm })
  } else {
    map.delete(alarm.id)
  }
  activeAlarms.value = [...map.values()].sort((a, b) => b.triggeredAt - a.triggeredAt)
}

function openAlarm(alarmId: string): void {
  void router.push({ name: 'alarms', query: { alarmId } })
}

function deviceIcon(type: DeviceType): Component {
  if (type === 'SPRINKLER') return Droplets
  if (type === 'CAMERA') return Cctv
  return Activity
}

function metricIcon(key: string): Component {
  if (key === 'temperature') return Thermometer
  if (key === 'windSpeed') return Wind
  if (key === 'humidity') return Droplets
  return Activity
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
  initScene()
  void loadSceneData()
})

onBeforeUnmount(() => {
  for (const unsubscribe of unsubscribers) unsubscribe()
  unsubscribers.length = 0
  loadSeq += 1
  if (reloadTimer) {
    clearTimeout(reloadTimer)
    reloadTimer = null
  }
  if (scene) {
    scene.dispose()
    scene = null
  }
  sceneReady.value = false
})
</script>

<template>
  <div class="scene-page">
    <PageHeader
      title="三维现场"
      subtitle="按场地坐标映射监测点与设备，实时呈现运行状态、活动报警与喷淋执行情况；点击标记查看点位详情。"
    >
      <template #actions>
        <span class="sync-stamp">
          <Clock3 :size="14" aria-hidden="true" />
          {{ lastLoadedAt ? `同步于 ${formatClock(lastLoadedAt)}` : '等待首次同步' }}
        </span>
        <button
          type="button"
          class="btn btn--secondary btn--sm"
          :disabled="!sceneReady || loading"
          title="恢复默认俯视视角"
          @click="resetView"
        >
          <RotateCcw :size="14" aria-hidden="true" />
          重置视角
        </button>
        <button
          type="button"
          class="btn btn--secondary btn--sm"
          :disabled="refreshing || loading"
          @click="manualRefresh"
        >
          <RefreshCw :size="14" :class="{ spin: refreshing || loading }" aria-hidden="true" />
          刷新
        </button>
      </template>
    </PageHeader>

    <div v-if="partialWarning && !loading" class="inline-alert inline-alert--warning scene-warning" role="status">
      <TriangleAlert :size="16" aria-hidden="true" />
      <span>{{ partialWarning }}</span>
    </div>

    <section class="card scene-card" aria-label="三维现场场景">
      <div
        ref="sceneContainer"
        class="scene-stage"
        :class="{ 'has-panel': Boolean(selectedPoint) && !sceneError }"
        role="region"
        aria-label="三维现场交互场景：拖拽旋转、滚轮缩放、右键平移，点击点位或设备标记查看详情"
      >
        <!-- HUD summary -->
        <div
          v-if="sceneReady && !loading && !loadError && !sceneError && points.length > 0"
          class="scene-hud"
          aria-label="现场概况"
        >
          <span class="hud-chip">
            <MapPinned :size="13" aria-hidden="true" />
            <span class="hud-label">监测点</span>
            <strong class="num">{{ points.length }}</strong>
          </span>
          <span class="hud-chip">
            <Boxes :size="13" aria-hidden="true" />
            <span class="hud-label">设备</span>
            <strong class="num">{{ devices.length }}</strong>
            <span class="hud-sub">在线 <span class="num">{{ onlineCount }}</span></span>
          </span>
          <span class="hud-chip" :class="{ 'hud-chip--alert': activeAlarmTotal > 0 }">
            <BellRing :size="13" aria-hidden="true" />
            <span class="hud-label">活动报警</span>
            <strong class="num">{{ activeAlarmTotal }}</strong>
          </span>
        </div>

        <!-- Legend -->
        <div
          v-if="sceneReady && !loading && !loadError && !sceneError && points.length > 0"
          class="scene-legend"
          aria-label="图例"
        >
          <div class="legend-row">
            <span class="legend-group-title">状态</span>
            <span class="legend-item"><i class="lg-dot lg-dot--online" />在线</span>
            <span class="legend-item"><i class="lg-dot lg-dot--offline" />离线</span>
            <span class="legend-item"><i class="lg-dot lg-dot--disabled" />已停用</span>
            <span class="legend-divider" aria-hidden="true" />
            <span class="legend-item">
              <svg class="lg-shape" viewBox="0 0 16 16" aria-hidden="true">
                <path d="M8 1.5 14 8 8 14.5 2 8Z" fill="none" stroke="currentColor" stroke-width="1.6" />
              </svg>
              环境传感器
            </span>
            <span class="legend-item">
              <svg class="lg-shape" viewBox="0 0 16 16" aria-hidden="true">
                <path d="M5 6h6v6H5zM8 2.5 10.2 6H5.8Z" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linejoin="round" />
              </svg>
              喷淋器
            </span>
            <span class="legend-item">
              <svg class="lg-shape" viewBox="0 0 16 16" aria-hidden="true">
                <rect x="2.5" y="4.5" width="9" height="6" rx="1" fill="none" stroke="currentColor" stroke-width="1.5" />
                <circle cx="12.5" cy="7.5" r="1.7" fill="none" stroke="currentColor" stroke-width="1.5" />
              </svg>
              摄像头
            </span>
          </div>
          <div class="legend-row">
            <span class="legend-item"><i class="lg-ring" />活动报警脉冲环</span>
            <span class="legend-item"><i class="lg-spray" />喷淋水流</span>
            <span class="legend-divider" aria-hidden="true" />
            <span class="legend-tip">拖拽旋转 · 滚轮缩放 · 右键平移 · 点击标记查看详情</span>
          </div>
        </div>

        <!-- Point info panel -->
        <aside
          v-if="selectedPoint && sceneReady && !sceneError"
          class="info-panel"
          aria-label="点位详情"
        >
          <div class="panel-head">
            <div class="panel-head-top">
              <span class="panel-eyebrow"><MapPin :size="13" aria-hidden="true" /> 监测点详情</span>
              <button type="button" class="icon-btn panel-close" aria-label="关闭点位详情" @click="clearSelection">
                <X :size="17" aria-hidden="true" />
              </button>
            </div>
            <h2 class="panel-title">{{ selectedPoint.name }}</h2>
            <p v-if="selectedPoint.description" class="panel-desc">{{ selectedPoint.description }}</p>
            <div class="panel-coords">
              <span class="coord-chip"><em>X</em><span class="num">{{ formatCoordinate(selectedPoint.x) }}</span> m</span>
              <span class="coord-chip"><em>Y</em><span class="num">{{ formatCoordinate(selectedPoint.y) }}</span> m</span>
              <span class="coord-chip"><em>Z</em><span class="num">{{ formatCoordinate(selectedPoint.z) }}</span> m</span>
            </div>
          </div>

          <div class="panel-scroll">
            <!-- Active alarms -->
            <section class="panel-section">
              <div class="panel-section-head">
                <h3><BellRing :size="14" aria-hidden="true" /> 活动报警</h3>
                <span class="panel-count" :class="{ 'is-alert': selectedPointAlarmCount > 0 }">
                  {{ selectedPointAlarmCount }} 条
                </span>
              </div>

              <div v-if="selectedPointAlarms.length > 0" class="p-alarm-list">
                <button
                  v-for="alarm in selectedPointAlarms"
                  :key="alarm.id"
                  type="button"
                  class="p-alarm"
                  :class="`p-alarm--${alarm.level.toLowerCase()}`"
                  @click="openAlarm(alarm.id)"
                >
                  <div class="p-alarm-top">
                    <StatusBadge
                      :tone="alarmLevelTone(alarm.level)"
                      dot
                      :pulse="alarm.level === 'CRITICAL'"
                    >
                      {{ alarmLevelLabel(alarm.level) }}
                    </StatusBadge>
                    <span class="p-alarm-type">{{ alarmTypeLabel(alarm.type) }}</span>
                    <StatusBadge :tone="alarmStatusTone(alarm.status)" dot>
                      {{ alarmStatusLabel(alarm.status) }}
                    </StatusBadge>
                  </div>
                  <p class="p-alarm-meta">
                    {{ alarm.deviceName || '关联设备' }}
                    <span class="meta-sep">·</span>
                    <span class="num">{{ formatShortDateTime(alarm.triggeredAt) }}</span>
                  </p>
                </button>
              </div>

              <div
                v-else-if="selectedPointAlarmCount > 0"
                class="inline-alert inline-alert--warning panel-note"
              >
                <AlertCircle :size="14" aria-hidden="true" />
                <span>该点位有 {{ selectedPointAlarmCount }} 条活动报警，详情暂不可用，请前往报警中心查看。</span>
              </div>

              <div v-else class="panel-ok">
                <span class="ok-dot" aria-hidden="true" />
                当前无活动报警
              </div>
            </section>

            <!-- Latest telemetry -->
            <section class="panel-section">
              <div class="panel-section-head">
                <h3><Activity :size="14" aria-hidden="true" /> 最新遥测</h3>
                <span v-if="selectedPointLatest" class="panel-meta num">
                  接收 {{ formatClock(selectedPointLatest.receivedAt) }}
                </span>
              </div>

              <div v-if="selectedPointLatest" class="p-latest">
                <div class="p-pm">
                  <span class="p-label">PM10 最新</span>
                  <span class="p-pm-val num">
                    {{ formatMetricValue('pm10', selectedPointLatest.metrics.pm10) }}
                    <small>μg/m³</small>
                  </span>
                </div>
                <div class="p-metrics">
                  <div v-for="metric in SECONDARY_METRICS" :key="metric.key" class="p-metric">
                    <span class="p-label">
                      <component :is="metricIcon(metric.key)" :size="11" aria-hidden="true" />
                      {{ metric.shortLabel }}
                    </span>
                    <span class="p-metric-val num">
                      {{ formatMetricValue(metric.key, selectedPointLatest.metrics[metric.key]) }}
                      <small>{{ metric.unit }}</small>
                    </span>
                  </div>
                </div>
                <p class="p-latest-foot num">
                  设备测量 {{ formatShortDateTime(selectedPointLatest.ts) }}
                  <span class="meta-sep">·</span>
                  服务端接收 {{ formatClock(selectedPointLatest.receivedAt) }}
                </p>
              </div>

              <div v-else class="panel-empty">
                <Activity :size="15" aria-hidden="true" />
                暂无遥测数据
              </div>
            </section>

            <!-- Devices -->
            <section class="panel-section">
              <div class="panel-section-head">
                <h3><Boxes :size="14" aria-hidden="true" /> 点位设备</h3>
                <span class="panel-meta num">
                  {{ selectedPointDevices.length }} 台
                  <template v-if="selectedPointSprinklerCount > 0">
                    · 喷淋器 {{ selectedPointSprinklerCount }} 台
                  </template>
                </span>
              </div>

              <div v-if="selectedPointDevices.length > 0" class="p-device-list">
                <div
                  v-for="device in selectedPointDevices"
                  :key="device.id"
                  class="p-device"
                  :class="{
                    'is-selected': device.id === selectedDeviceId,
                    'is-disabled': device.status === 'DISABLED',
                  }"
                >
                  <span class="p-device-icon" :class="`p-device-icon--${device.type.toLowerCase()}`" aria-hidden="true">
                    <component :is="deviceIcon(device.type)" :size="15" />
                  </span>
                  <div class="p-device-main">
                    <div class="p-device-title">
                      <span class="p-device-name">{{ device.name }}</span>
                      <span class="p-device-type">{{ deviceTypeLabel(device.type) }}</span>
                    </div>
                    <div class="p-device-tags">
                      <StatusBadge
                        :tone="deviceStatusTone(device.status)"
                        dot
                        :pulse="device.status === 'ONLINE'"
                      >
                        {{ deviceStatusLabel(device.status) }}
                      </StatusBadge>
                      <template v-if="device.type === 'SPRINKLER'">
                        <StatusBadge
                          v-if="device.actuatorState === 'SPRAYING'"
                          tone="spraying"
                          dot
                          pulse
                        >
                          <Droplets :size="11" aria-hidden="true" />
                          喷淋中
                        </StatusBadge>
                        <StatusBadge v-else-if="device.actuatorState === 'IDLE'" tone="neutral" dot>
                          待机
                        </StatusBadge>
                        <StatusBadge v-else tone="disabled" dot>未上报</StatusBadge>
                      </template>
                      <span v-if="device.lastActiveAt" class="p-device-time num">
                        {{ formatClock(device.lastActiveAt) }}
                      </span>
                    </div>
                  </div>
                </div>
              </div>

              <div v-else class="panel-empty">
                <Info :size="15" aria-hidden="true" />
                该点位尚未绑定设备
              </div>
            </section>
          </div>
        </aside>

        <!-- Empty state -->
        <div
          v-if="sceneReady && !loading && !loadError && !sceneError && points.length === 0"
          class="scene-overlay scene-overlay--empty"
        >
          <div class="overlay-card">
            <EmptyState
              title="暂无监测点"
              description="管理员在监测点管理中创建点位并绑定设备后，三维现场会按坐标自动生成监测点与设备标记。"
              :icon="MapPinned"
            >
              <RouterLink to="/points" class="btn btn--primary btn--sm">前往监测点管理</RouterLink>
            </EmptyState>
          </div>
        </div>

        <!-- WebGL error -->
        <div v-if="sceneError" class="scene-overlay" role="alert">
          <div class="overlay-card">
            <div class="overlay-icon overlay-icon--error" aria-hidden="true">
              <TriangleAlert :size="24" />
            </div>
            <p class="overlay-title">三维场景不可用</p>
            <p class="overlay-desc">{{ sceneError }}</p>
            <button type="button" class="btn btn--secondary btn--sm" @click="retryScene">
              <RefreshCw :size="14" aria-hidden="true" />
              重试初始化
            </button>
          </div>
        </div>

        <!-- Initial loading -->
        <div
          v-else-if="loading && points.length === 0 && devices.length === 0"
          class="scene-overlay"
          role="status"
        >
          <div class="overlay-card">
            <span class="overlay-spinner"><RefreshCw :size="22" class="spin" aria-hidden="true" /></span>
            <p class="overlay-title">正在加载三维现场…</p>
            <p class="overlay-desc">正在同步监测点坐标、设备状态与活动报警。</p>
          </div>
        </div>

        <!-- Fatal load error -->
        <div v-else-if="isFatalEmpty" class="scene-overlay" role="alert">
          <div class="overlay-card overlay-card--wide">
            <ErrorState :message="loadError" title="三维现场数据加载失败" @retry="retryLoad" />
          </div>
        </div>
      </div>
    </section>

    <p class="scene-foot-note">
      三维场景为示意性展示，位置由监测点 X / Z 坐标与 Y 高度决定；设备颜色表示运行状态，橙黄色脉冲环表示活动报警，青色水柱表示喷淋器正在执行喷淋。
    </p>
  </div>
</template>

<style scoped>
.sync-stamp {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--text-muted);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.scene-warning {
  margin-bottom: 14px;
}

.scene-card {
  padding: 0;
  overflow: hidden;
}

.scene-stage {
  position: relative;
  height: clamp(560px, calc(100dvh - 252px), 800px);
  min-height: 540px;
  background:
    radial-gradient(900px 480px at 50% 8%, rgba(24, 61, 95, 0.35), transparent 68%),
    #07101d;
  overflow: hidden;
  isolation: isolate;
}

.scene-stage::before {
  content: "";
  position: absolute;
  inset: 0;
  z-index: 1;
  pointer-events: none;
  background: radial-gradient(ellipse at 50% 42%, transparent 46%, rgba(3, 8, 15, 0.5) 100%);
}

/* ---------- HUD ---------- */
.scene-hud {
  position: absolute;
  top: 14px;
  left: 14px;
  z-index: 4;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  max-width: calc(100% - 28px);
}

.hud-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 9px;
  border: 1px solid rgba(143, 173, 205, 0.22);
  border-radius: 7px;
  background: rgba(6, 16, 29, 0.82);
  color: var(--text-secondary);
  font-size: 11.5px;
  line-height: 1.3;
  backdrop-filter: blur(8px);
  box-shadow: 0 6px 18px rgba(0, 0, 0, 0.25);
}

.hud-chip svg {
  color: var(--text-muted);
}

.hud-chip strong {
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 650;
}

.hud-label {
  color: var(--text-muted);
}

.hud-sub {
  color: var(--text-muted);
  font-size: 11px;
}

.hud-sub .num {
  color: var(--green-text);
  font-weight: 600;
}

.hud-chip--alert {
  border-color: var(--amber-border);
  background: rgba(43, 28, 8, 0.88);
  color: var(--amber-text);
}

.hud-chip--alert svg {
  color: var(--amber);
}

.hud-chip--alert strong {
  color: var(--amber-text);
}

.hud-chip--alert .hud-label {
  color: var(--amber-text);
}

/* ---------- Legend ---------- */
.scene-legend {
  position: absolute;
  left: 14px;
  bottom: 14px;
  z-index: 4;
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-width: min(570px, calc(100% - 28px));
  padding: 9px 11px;
  border: 1px solid rgba(143, 173, 205, 0.2);
  border-radius: 9px;
  background: rgba(6, 16, 29, 0.82);
  color: var(--text-secondary);
  font-size: 11px;
  line-height: 1.5;
  backdrop-filter: blur(8px);
  box-shadow: 0 8px 24px rgba(0, 0, 0, 0.28);
}

.scene-stage.has-panel .scene-legend {
  max-width: calc(100% - 400px);
}

.legend-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 10px;
}

.legend-group-title {
  color: var(--text-faint);
  font-size: 10.5px;
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  white-space: nowrap;
}

.legend-divider {
  width: 1px;
  height: 12px;
  background: var(--border-default);
}

.lg-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  display: inline-block;
}

.lg-dot--online {
  background: #2fe0ae;
}

.lg-dot--offline {
  background: #ff6b60;
}

.lg-dot--disabled {
  background: #6d8197;
}

.lg-shape {
  width: 13px;
  height: 13px;
  color: var(--text-secondary);
}

.lg-ring {
  width: 11px;
  height: 11px;
  border-radius: 50%;
  border: 2px solid var(--amber);
  display: inline-block;
  opacity: 0.9;
}

.lg-spray {
  width: 11px;
  height: 11px;
  border-radius: 50%;
  display: inline-block;
  background: radial-gradient(circle at 50% 80%, rgba(82, 220, 255, 0.95), rgba(82, 220, 255, 0.1) 70%);
  border: 1px solid rgba(82, 220, 255, 0.5);
}

.legend-tip {
  color: var(--text-muted);
  font-size: 10.5px;
}

/* ---------- Info panel ---------- */
.info-panel {
  position: absolute;
  top: 14px;
  right: 14px;
  bottom: 14px;
  z-index: 6;
  display: flex;
  flex-direction: column;
  width: 356px;
  max-width: calc(100% - 28px);
  border: 1px solid rgba(143, 173, 205, 0.26);
  border-radius: 13px;
  background: rgba(8, 20, 35, 0.93);
  box-shadow: 0 20px 56px rgba(0, 0, 0, 0.48);
  backdrop-filter: blur(14px);
  overflow: hidden;
}

.panel-head {
  flex: none;
  padding: 14px 15px 13px;
  border-bottom: 1px solid var(--border-subtle);
  background: linear-gradient(180deg, rgba(22, 46, 72, 0.55), rgba(8, 20, 35, 0));
}

.panel-head-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
}

.panel-eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--amber-text);
  font-size: 11px;
  font-weight: 550;
}

.panel-close {
  width: 28px;
  height: 28px;
  margin: -4px -5px -4px 0;
}

.panel-title {
  color: var(--text-primary);
  font-size: 19px;
  font-weight: 650;
  line-height: 1.35;
  letter-spacing: -0.01em;
  overflow-wrap: anywhere;
}

.panel-desc {
  margin-top: 4px;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.55;
}

.panel-coords {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 9px;
}

.coord-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 6px;
  border: 1px solid var(--border-subtle);
  border-radius: 5px;
  background: rgba(5, 14, 26, 0.55);
  color: var(--text-primary);
  font-size: 11px;
  line-height: 1.5;
  white-space: nowrap;
}

.coord-chip em {
  color: var(--amber-text);
  font-family: var(--font-mono);
  font-size: 9.5px;
  font-style: normal;
  font-weight: 500;
}

.coord-chip .num {
  color: var(--text-secondary);
}

.panel-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 4px 15px 16px;
  overscroll-behavior: contain;
}

.panel-section {
  padding: 13px 0 12px;
  border-bottom: 1px solid var(--border-subtle);
}

.panel-section:last-child {
  border-bottom: none;
  padding-bottom: 2px;
}

.panel-section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 9px;
}

.panel-section-head h3 {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--text-primary);
  font-size: 12.5px;
  font-weight: 650;
  line-height: 1.4;
}

.panel-section-head h3 svg {
  color: var(--amber);
}

.panel-count {
  padding: 1px 7px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-pill);
  background: rgba(143, 173, 205, 0.07);
  color: var(--text-muted);
  font-size: 10.5px;
  font-weight: 550;
}

.panel-count.is-alert {
  color: var(--amber-text);
  border-color: var(--amber-border);
  background: var(--amber-soft);
}

.panel-meta {
  color: var(--text-muted);
  font-size: 10.5px;
  white-space: nowrap;
}

.panel-ok {
  display: flex;
  align-items: center;
  gap: 6px;
  color: var(--text-muted);
  font-size: 12px;
}

.ok-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--green);
}

.panel-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 14px 8px;
  border: 1px dashed var(--border-subtle);
  border-radius: var(--radius-sm);
  color: var(--text-muted);
  font-size: 12px;
}

.panel-note {
  padding: 9px 10px;
  font-size: 11.5px;
}

/* Panel alarms */
.p-alarm-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.p-alarm {
  display: flex;
  flex-direction: column;
  gap: 4px;
  width: 100%;
  padding: 8px 9px 8px 11px;
  border: 1px solid var(--border-subtle);
  border-left: 3px solid var(--amber);
  border-radius: var(--radius-sm);
  background: rgba(5, 14, 26, 0.45);
  text-align: left;
  transition:
    border-color var(--speed-fast) ease,
    background-color var(--speed-fast) ease;
}

.p-alarm--critical {
  border-left-color: var(--red);
}

.p-alarm:hover {
  border-color: var(--border-default);
  border-left-color: var(--amber);
  background: rgba(22, 43, 69, 0.65);
}

.p-alarm--critical:hover {
  border-left-color: var(--red);
}

.p-alarm-top {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
}

.p-alarm-type {
  color: var(--text-primary);
  font-size: 12.5px;
  font-weight: 600;
}

.p-alarm-meta {
  color: var(--text-muted);
  font-size: 11px;
  line-height: 1.4;
}

.meta-sep {
  margin: 0 4px;
  color: var(--text-faint);
}

/* Panel latest */
.p-latest {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 11px 12px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: rgba(5, 14, 26, 0.45);
}

.p-pm {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
}

.p-label {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  color: var(--text-muted);
  font-size: 10.5px;
  line-height: 1.35;
}

.p-pm-val {
  color: var(--amber-text);
  font-size: 24px;
  font-weight: 700;
  line-height: 1.15;
  letter-spacing: -0.02em;
}

.p-pm-val small {
  color: var(--text-muted);
  font-size: 10px;
  font-weight: 450;
  letter-spacing: 0;
}

.p-metrics {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 7px 12px;
  padding-top: 9px;
  border-top: 1px dashed var(--border-subtle);
}

.p-metric {
  display: flex;
  flex-direction: column;
  gap: 1px;
  min-width: 0;
}

.p-metric-val {
  color: var(--text-primary);
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.35;
  white-space: nowrap;
}

.p-metric-val small {
  color: var(--text-muted);
  font-size: 10px;
  font-weight: 450;
}

.p-latest-foot {
  padding-top: 8px;
  border-top: 1px dashed var(--border-subtle);
  color: var(--text-muted);
  font-size: 10.5px;
  line-height: 1.45;
}

/* Panel devices */
.p-device-list {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.p-device {
  display: flex;
  align-items: flex-start;
  gap: 9px;
  padding: 8px 9px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: rgba(5, 14, 26, 0.42);
}

.p-device.is-selected {
  border-color: var(--amber-border);
  background: rgba(246, 167, 35, 0.07);
}

.p-device.is-disabled {
  opacity: 0.78;
}

.p-device-icon {
  display: grid;
  place-items: center;
  width: 28px;
  height: 28px;
  flex: none;
  border: 1px solid var(--border-default);
  border-radius: 7px;
  background: rgba(143, 173, 205, 0.08);
  color: var(--text-secondary);
}

.p-device-icon--env_sensor {
  color: var(--amber-text);
  border-color: var(--amber-border);
  background: var(--amber-soft);
}

.p-device-icon--sprinkler {
  color: var(--teal-text);
  border-color: var(--teal-border);
  background: var(--teal-soft);
}

.p-device-icon--camera {
  color: var(--blue-text);
  border-color: var(--blue-border);
  background: var(--blue-soft);
}

.p-device-main {
  flex: 1;
  min-width: 0;
}

.p-device-title {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 4px 6px;
}

.p-device-name {
  color: var(--text-primary);
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.4;
  overflow-wrap: anywhere;
}

.p-device-type {
  color: var(--text-muted);
  font-size: 10.5px;
}

.p-device-tags {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 4px;
}

.p-device-time {
  color: var(--text-faint);
  font-size: 10px;
}

/* ---------- Overlays ---------- */
.scene-overlay {
  position: absolute;
  inset: 0;
  z-index: 10;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  background: rgba(5, 12, 21, 0.8);
  backdrop-filter: blur(5px);
}

.scene-overlay--empty {
  background: rgba(5, 12, 21, 0.55);
  backdrop-filter: blur(2px);
}

.overlay-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  width: min(100%, 420px);
  padding: 28px 24px;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-lg);
  background: rgba(11, 25, 43, 0.94);
  box-shadow: var(--shadow-pop);
  text-align: center;
}

.overlay-card--wide {
  width: min(100%, 500px);
  padding: 10px;
}

.overlay-icon {
  display: grid;
  place-items: center;
  width: 50px;
  height: 50px;
  border-radius: 13px;
  border: 1px solid var(--border-default);
  background: rgba(143, 173, 205, 0.08);
  color: var(--text-secondary);
}

.overlay-icon--error {
  border-color: var(--red-border);
  background: var(--red-soft);
  color: var(--red-text);
}

.overlay-spinner {
  display: grid;
  place-items: center;
  width: 50px;
  height: 50px;
  border-radius: 13px;
  border: 1px solid var(--teal-border);
  background: var(--teal-soft);
  color: var(--teal-text);
}

.overlay-title {
  color: var(--text-primary);
  font-size: 15.5px;
  font-weight: 650;
}

.overlay-desc {
  max-width: 360px;
  color: var(--text-muted);
  font-size: 12.5px;
  line-height: 1.6;
}

.scene-foot-note {
  margin-top: 12px;
  color: var(--text-muted);
  font-size: 11.5px;
  line-height: 1.6;
}

/* ---------- 3D runtime labels (CSS2DRenderer) ---------- */
:deep(.site-label) {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 8px;
  border: 1px solid rgba(143, 173, 205, 0.28);
  border-radius: 7px;
  background: rgba(6, 16, 29, 0.88);
  color: #e9f2fb;
  font-family: var(--font-sans);
  font-size: 11px;
  line-height: 1.3;
  white-space: nowrap;
  box-shadow: 0 6px 18px rgba(0, 0, 0, 0.36);
  backdrop-filter: blur(6px);
  user-select: none;
  cursor: pointer;
  transition:
    border-color 140ms ease,
    background-color 140ms ease,
    box-shadow 140ms ease;
}

:deep(.site-label.is-actionable) {
  pointer-events: auto;
}

:deep(.site-label:focus-visible) {
  outline: 2px solid #ffc766;
  outline-offset: 2px;
}

:deep(.site-point-label) {
  padding: 5px 9px;
  gap: 6px;
  border-color: rgba(45, 212, 191, 0.34);
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.01em;
}

:deep(.site-point-dot) {
  width: 7px;
  height: 7px;
  flex: none;
  border-radius: 50%;
  background: #2dd4bf;
  box-shadow: 0 0 0 3px rgba(45, 212, 191, 0.16);
}

:deep(.site-point-name) {
  color: #eff7ff;
}

:deep(.site-point-label.has-alarm) {
  border-color: rgba(255, 176, 32, 0.78);
  background: rgba(38, 24, 7, 0.92);
  box-shadow:
    0 0 0 1px rgba(255, 176, 32, 0.25),
    0 6px 20px rgba(0, 0, 0, 0.42);
}

:deep(.site-point-label.has-alarm .site-point-dot) {
  background: #ffb020;
  box-shadow: 0 0 0 3px rgba(255, 176, 32, 0.2);
}

:deep(.site-point-alert) {
  display: inline-flex;
  align-items: center;
  padding: 1px 5px;
  border-radius: 999px;
  background: #ffb020;
  color: #201403;
  font-size: 9.5px;
  font-weight: 700;
  line-height: 1.5;
}

:deep(.site-point-alert[hidden]) {
  display: none;
}

:deep(.site-point-label.is-selected) {
  border-color: #ffd166;
  background: rgba(24, 29, 32, 0.95);
  box-shadow:
    0 0 0 1px rgba(255, 209, 102, 0.42),
    0 8px 22px rgba(0, 0, 0, 0.45);
}

:deep(.site-device-label) {
  padding: 3px 7px;
  gap: 4px;
  font-size: 10.5px;
  background: rgba(5, 14, 26, 0.86);
}

:deep(.site-dev-badge) {
  display: inline-flex;
  align-items: center;
  padding: 0 4px;
  border-radius: 3px;
  background: rgba(143, 173, 205, 0.16);
  color: #acc0d5;
  font-size: 9px;
  font-weight: 600;
  line-height: 1.55;
}

:deep(.site-device-label.type-env_sensor .site-dev-badge) {
  color: #ffc766;
  background: rgba(246, 167, 35, 0.16);
}

:deep(.site-device-label.type-sprinkler .site-dev-badge) {
  color: #6cebdc;
  background: rgba(45, 212, 191, 0.15);
}

:deep(.site-device-label.type-camera .site-dev-badge) {
  color: #96cdff;
  background: rgba(104, 183, 255, 0.15);
}

:deep(.site-dev-name) {
  max-width: 108px;
  overflow: hidden;
  text-overflow: ellipsis;
  color: #dbe7f3;
  font-weight: 500;
}

:deep(.site-dev-state) {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 9.5px;
  font-weight: 600;
  color: #9aacc0;
}

:deep(.site-dev-state::before) {
  content: "";
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: currentColor;
}

:deep(.site-device-label.is-online .site-dev-state) {
  color: #65e6bb;
}

:deep(.site-device-label.is-offline .site-dev-state) {
  color: #ff928b;
}

:deep(.site-device-label.is-disabled) {
  opacity: 0.62;
}

:deep(.site-device-label.is-disabled .site-dev-state) {
  color: #9aacc0;
}

:deep(.site-device-label.is-spraying) {
  border-color: rgba(82, 220, 255, 0.68);
  background: rgba(4, 25, 38, 0.94);
  box-shadow:
    0 0 0 1px rgba(82, 220, 255, 0.16),
    0 6px 18px rgba(0, 0, 0, 0.36);
}

:deep(.site-device-label.is-spraying .site-dev-state) {
  color: #7fe8ff;
}

:deep(.site-device-label.is-selected) {
  border-color: #ffd166;
  box-shadow:
    0 0 0 1px rgba(255, 209, 102, 0.36),
    0 6px 18px rgba(0, 0, 0, 0.4);
}

/* ---------- Responsive ---------- */
@media (max-width: 1100px) {
  .scene-stage.has-panel .scene-legend {
    max-width: calc(100% - 28px);
    bottom: auto;
    top: 56px;
  }
}

@media (max-width: 860px) {
  .scene-stage {
    height: clamp(520px, 72dvh, 720px);
    min-height: 500px;
  }

  .scene-legend {
    display: none;
  }

  .info-panel {
    top: auto;
    left: 10px;
    right: 10px;
    bottom: 10px;
    width: auto;
    max-width: none;
    max-height: 62%;
  }

  .scene-hud {
    top: 10px;
    left: 10px;
  }
}

@media (max-width: 520px) {
  .hud-sub {
    display: none;
  }

  .overlay-card {
    padding: 22px 16px;
  }

  .scene-foot-note {
    font-size: 11px;
  }
}
</style>
