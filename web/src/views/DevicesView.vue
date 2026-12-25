<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch, type Component } from 'vue'
import {
  Activity,
  AlertCircle,
  Cctv,
  Clock3,
  Cpu,
  Droplets,
  Filter,
  KeyRound,
  LockKeyhole,
  Pencil,
  Plus,
  RefreshCw,
  RotateCcw,
  Trash2,
} from 'lucide-vue-next'
import {
  deleteDevice,
  listDevices,
  listMonitoringPoints,
  resetDeviceCredentials,
  updateDevice,
  type DeviceListParams,
} from '@/api'
import type {
  Device,
  DeviceCredentialsResult,
  DeviceStatus,
  DeviceType,
  MonitoringPoint,
  PageResult,
  WsActuatorStateData,
  WsDeviceStatusData,
} from '@/api/types'
import { getErrorMessage } from '@/api/http'
import DeviceDetailDrawer from '@/components/devices/DeviceDetailDrawer.vue'
import DeviceFormModal from '@/components/devices/DeviceFormModal.vue'
import ConfirmDialog from '@/components/ui/ConfirmDialog.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import PageHeader from '@/components/ui/PageHeader.vue'
import Pagination from '@/components/ui/Pagination.vue'
import SecretRevealModal from '@/components/ui/SecretRevealModal.vue'
import StatusBadge from '@/components/ui/StatusBadge.vue'
import { isAdmin } from '@/composables/useAuth'
import { useNow } from '@/composables/useNow'
import { subscribeMonitorEvent } from '@/composables/useMonitorSocket'
import { useResync } from '@/composables/useSync'
import { toast } from '@/composables/useToast'
import {
  deviceStatusLabel,
  deviceStatusTone,
  deviceTypeLabel,
  formatClock,
  formatDateTime,
  formatRelativeTime,
  shortId,
} from '@/utils/format'

const PAGE_SIZE = 10

const filters = reactive<{
  type: '' | DeviceType
  status: '' | DeviceStatus
  pointId: string
}>({
  type: '',
  status: '',
  pointId: '',
})

const devices = ref<Device[]>([])
const total = ref(0)
const page = ref(1)
const points = ref<MonitoringPoint[]>([])
const loading = ref(false)
const initialLoading = ref(true)
const loadError = ref('')
const refreshing = ref(false)
const lastLoadedAt = ref<number | null>(null)
const now = useNow(15000)
const togglingId = ref<string | null>(null)

const drawerOpen = ref(false)
const drawerDeviceId = ref<string | null>(null)
const drawerInitialDevice = ref<Device | null>(null)

const formOpen = ref(false)
const formMode = ref<'create' | 'edit'>('create')
const formDevice = ref<Device | null>(null)

interface SecretState {
  value: string
  kind: 'secret' | 'streamKey'
  deviceName: string
  deviceId: string
  deviceType: string
}

const secretState = ref<SecretState | null>(null)

type ConfirmKind = 'delete' | 'reset' | 'disable'

interface ConfirmState {
  kind: ConfirmKind
  device: Device
}

const confirmState = ref<ConfirmState | null>(null)
const confirmLoading = ref(false)

let listSeq = 0
let filterTimer: ReturnType<typeof setTimeout> | null = null
let liveTimer: ReturnType<typeof setTimeout> | null = null

const hasActiveFilters = computed(
  () => Boolean(filters.type) || Boolean(filters.status) || Boolean(filters.pointId),
)

const confirmTitle = computed(() => {
  switch (confirmState.value?.kind) {
    case 'delete':
      return '删除设备'
    case 'reset':
      return '重置设备凭据'
    case 'disable':
      return '停用设备'
    default:
      return '确认操作'
  }
})

const confirmMessage = computed(() => {
  const state = confirmState.value
  if (!state) return ''
  if (state.kind === 'delete') return `确定删除设备「${state.device.name}」？`
  if (state.kind === 'reset') {
    const kind = state.device.type === 'CAMERA' ? '推流密钥 streamKey' : '设备密钥 secret'
    return `确定重置「${state.device.name}」的${kind}？`
  }
  return `确定停用设备「${state.device.name}」？`
})

const confirmDetail = computed(() => {
  const state = confirmState.value
  if (!state) return ''
  if (state.kind === 'delete') {
    return '删除后将立即断开设备连接并逻辑删除该设备，释放监测点绑定；历史遥测、报警与命令记录会保留，设备无法在列表中恢复。'
  }
  if (state.kind === 'reset') {
    return '重置后旧凭据立即失效，现有设备连接或摄像头推流会被断开；新凭据仅显示一次，关闭弹窗后无法再次查看。'
  }
  return '停用后立即断开当前连接，设备状态变为“已停用”，重新启用后需等待设备重新认证或推流。'
})

const confirmText = computed(() => {
  switch (confirmState.value?.kind) {
    case 'delete':
      return '删除设备'
    case 'reset':
      return '重置凭据'
    case 'disable':
      return '停用设备'
    default:
      return '确认'
  }
})

function typeIcon(type: DeviceType): Component {
  if (type === 'SPRINKLER') return Droplets
  if (type === 'CAMERA') return Cctv
  return Activity
}

function buildParams(): DeviceListParams {
  const params: DeviceListParams = { page: page.value, size: PAGE_SIZE }
  if (filters.type) params.type = filters.type
  if (filters.status) params.status = filters.status
  if (filters.pointId) params.pointId = filters.pointId
  return params
}

async function loadPoints(): Promise<void> {
  try {
    const result = await listMonitoringPoints({ page: 1, size: 100 })
    points.value = result.items ?? []
  } catch {
    // 点位筛选为附加能力，失败不阻断设备列表
  }
}

async function loadDevices(): Promise<void> {
  const seq = ++listSeq
  const requestedPage = page.value
  loading.value = true
  loadError.value = ''
  try {
    const result: PageResult<Device> = await listDevices(buildParams())
    if (seq !== listSeq) return
    const nextTotal = Number(result.total ?? 0)
    const maxPage = Math.max(1, Math.ceil(nextTotal / PAGE_SIZE))
    if (requestedPage > maxPage && nextTotal > 0) {
      page.value = 1
      void loadDevices()
      return
    }
    devices.value = result.items ?? []
    total.value = nextTotal
    lastLoadedAt.value = Date.now()
  } catch (error) {
    if (seq !== listSeq) return
    loadError.value = getErrorMessage(error, '加载设备列表失败')
  } finally {
    if (seq === listSeq) {
      loading.value = false
      initialLoading.value = false
    }
  }
}

async function resyncAll(): Promise<void> {
  await Promise.allSettled([loadPoints(), loadDevices()])
}

async function manualRefresh(): Promise<void> {
  if (refreshing.value) return
  refreshing.value = true
  try {
    await resyncAll()
  } finally {
    refreshing.value = false
  }
}

useResync(resyncAll)

watch(
  () => ({ ...filters }),
  () => {
    if (filterTimer) clearTimeout(filterTimer)
    filterTimer = setTimeout(() => {
      filterTimer = null
      page.value = 1
      void loadDevices()
    }, 180)
  },
  { deep: true },
)

function resetFilters(): void {
  filters.type = ''
  filters.status = ''
  filters.pointId = ''
}

function changePage(nextPage: number): void {
  if (nextPage === page.value) return
  page.value = nextPage
  void loadDevices()
}

function scheduleLiveReload(delay = 320): void {
  if (liveTimer) clearTimeout(liveTimer)
  liveTimer = setTimeout(() => {
    liveTimer = null
    void loadDevices()
  }, delay)
}

/* ---------- Local mutations ---------- */
function upsertLocal(next: Device): void {
  const index = devices.value.findIndex((item) => item.id === next.id)
  if (index !== -1) {
    devices.value[index] = next
  }
}

function handleDrawerUpdated(updated: Device): void {
  upsertLocal(updated)
}

function openDetail(device: Device): void {
  drawerInitialDevice.value = device
  drawerDeviceId.value = device.id
  drawerOpen.value = true
}

function closeDrawer(): void {
  drawerOpen.value = false
}

function openCreate(): void {
  formMode.value = 'create'
  formDevice.value = null
  formOpen.value = true
}

function openEdit(device: Device): void {
  formMode.value = 'edit'
  formDevice.value = device
  formOpen.value = true
}

function handleSaved(payload: { mode: 'create' | 'edit'; result: DeviceCredentialsResult }): void {
  const { mode, result } = payload
  if (mode === 'edit') {
    if (result.device) {
      upsertLocal(result.device)
      toast.success(`设备「${result.device.name}」已更新`)
    } else {
      toast.success('设备信息已更新')
    }
    void loadDevices()
    return
  }

  const created = result.device
  page.value = 1
  void loadDevices()

  const isStreamKey = typeof result.streamKey === 'string' && result.streamKey.length > 0
  const token = isStreamKey ? result.streamKey : (result.secret ?? '')

  if (!created) {
    toast.warning('设备已创建，但响应中未包含设备信息，请刷新列表确认')
    return
  }
  if (!token) {
    toast.warning(`设备「${created.name}」已创建，但响应中未返回一次性凭据，请重置凭据后保存`)
    return
  }

  secretState.value = {
    value: token ?? '',
    kind: isStreamKey ? 'streamKey' : 'secret',
    deviceName: created.name,
    deviceId: created.id,
    deviceType: created.type,
  }
  toast.success(`设备「${created.name}」已创建`)
}

function closeSecretModal(): void {
  secretState.value = null
}

/* ---------- Enable / disable ---------- */
async function toggleEnabled(device: Device): Promise<void> {
  if (togglingId.value) return
  if (device.enabled) {
    confirmState.value = { kind: 'disable', device }
    return
  }
  togglingId.value = device.id
  try {
    const updated = await updateDevice(device.id, { enabled: true })
    upsertLocal(updated)
    toast.success(`设备「${device.name}」已启用`, '重新启用后需等待设备重新连接')
  } catch (error) {
    toast.error(getErrorMessage(error, '启用设备失败，请稍后重试'))
    void loadDevices()
  } finally {
    togglingId.value = null
  }
}

function requestDelete(device: Device): void {
  confirmState.value = { kind: 'delete', device }
}

function requestReset(device: Device): void {
  confirmState.value = { kind: 'reset', device }
}

function cancelConfirm(): void {
  if (confirmLoading.value) return
  confirmState.value = null
}

async function executeConfirm(): Promise<void> {
  const state = confirmState.value
  if (!state || confirmLoading.value) return
  const { kind, device } = state
  confirmLoading.value = true
  togglingId.value = device.id

  try {
    if (kind === 'delete') {
      await deleteDevice(device.id)
      confirmState.value = null
      toast.success(`设备「${device.name}」已删除`)
      if (drawerDeviceId.value === device.id) {
        drawerOpen.value = false
        drawerDeviceId.value = null
        drawerInitialDevice.value = null
      }
      if (devices.value.length === 1 && page.value > 1) {
        page.value -= 1
      }
      await loadDevices()
    } else if (kind === 'reset') {
      const result = await resetDeviceCredentials(device.id)
      confirmState.value = null
      const nextDevice = result.device ?? { ...device }
      upsertLocal(nextDevice)
      const isStreamKey = typeof result.streamKey === 'string' && result.streamKey.length > 0
      const token = isStreamKey ? result.streamKey : (result.secret ?? '')
      if (token) {
        secretState.value = {
          value: token ?? '',
          kind: isStreamKey || (!result.secret && device.type === 'CAMERA') ? 'streamKey' : 'secret',
          deviceName: nextDevice.name,
          deviceId: nextDevice.id,
          deviceType: nextDevice.type,
        }
        toast.success('设备凭据已重置，请立即保存新凭据')
      } else {
        toast.warning('凭据已重置，但响应中未返回新凭据，请稍后重试或检查后端响应')
      }
      void loadDevices()
    } else {
      const updated = await updateDevice(device.id, { enabled: false })
      confirmState.value = null
      upsertLocal(updated)
      toast.success(`设备「${device.name}」已停用`)
      void loadDevices()
    }
  } catch (error) {
    toast.error(getErrorMessage(error, '操作失败，请稍后重试'))
    confirmState.value = null
    void loadDevices()
  } finally {
    confirmLoading.value = false
    togglingId.value = null
  }
}

/* ---------- Realtime events ---------- */
function handleDeviceStatusEvent(data: WsDeviceStatusData): void {
  if (!data || !data.deviceId) return
  const index = devices.value.findIndex((item) => item.id === data.deviceId)
  if (index === -1) {
    scheduleLiveReload()
    return
  }
  const prev = devices.value[index]
  if (prev) {
    const actuatorChanged =
      data.actuatorState !== undefined && data.actuatorState !== prev.actuatorState
    devices.value[index] = {
      ...prev,
      name: data.name || prev.name,
      pointId: data.pointId || prev.pointId,
      enabled: data.enabled,
      status: data.status,
      actuatorState:
        data.actuatorState !== undefined ? data.actuatorState : prev.actuatorState,
      actuatorStateAt: actuatorChanged ? Date.now() : prev.actuatorStateAt,
    }
  }
  scheduleLiveReload()
}

function handleActuatorEvent(data: WsActuatorStateData): void {
  if (!data || !data.deviceId) return
  const item = devices.value.find((entry) => entry.id === data.deviceId)
  if (!item) {
    scheduleLiveReload()
    return
  }
  item.actuatorState = data.state
  item.actuatorStateAt = data.at
}

const unsubscribers: Array<() => void> = []

onMounted(() => {
  unsubscribers.push(
    subscribeMonitorEvent('DEVICE_STATUS_CHANGED', handleDeviceStatusEvent),
    subscribeMonitorEvent('ACTUATOR_STATE_CHANGED', handleActuatorEvent),
  )
  void loadPoints()
  void loadDevices()
})

onBeforeUnmount(() => {
  for (const unsubscribe of unsubscribers) unsubscribe()
  unsubscribers.length = 0
  if (filterTimer) {
    clearTimeout(filterTimer)
    filterTimer = null
  }
  if (liveTimer) {
    clearTimeout(liveTimer)
    liveTimer = null
  }
  listSeq += 1
})
</script>

<template>
  <div class="devices-page">
    <PageHeader
      title="设备管理"
      subtitle="管理环境传感器、喷淋器与摄像头，查看运行状态、下发喷淋指令并维护接入凭据。"
    >
      <template #actions>
        <span class="sync-stamp">
          <Clock3 :size="14" aria-hidden="true" />
          {{ lastLoadedAt ? `同步于 ${formatClock(lastLoadedAt)}` : '等待首次同步' }}
        </span>
        <button
          type="button"
          class="btn btn--secondary btn--sm"
          :disabled="refreshing || initialLoading"
          @click="manualRefresh"
        >
          <RefreshCw :size="14" :class="{ spin: refreshing || loading }" aria-hidden="true" />
          刷新
        </button>
        <button v-if="isAdmin" type="button" class="btn btn--primary btn--sm" @click="openCreate">
          <Plus :size="15" aria-hidden="true" />
          新增设备
        </button>
      </template>
    </PageHeader>

    <!-- Filters -->
    <section class="card filter-card" aria-label="设备筛选">
      <div class="filter-head">
        <div class="filter-title">
          <Filter :size="15" aria-hidden="true" />
          <span>筛选条件</span>
          <span v-if="hasActiveFilters" class="filter-count">已启用</span>
        </div>
        <button
          type="button"
          class="btn btn--ghost btn--sm"
          :disabled="!hasActiveFilters"
          @click="resetFilters"
        >
          <RotateCcw :size="13" aria-hidden="true" />
          重置筛选
        </button>
      </div>

      <div class="filter-bar">
        <label class="filter-field">
          <span>设备类型</span>
          <select v-model="filters.type" class="select select--sm">
            <option value="">全部类型</option>
            <option value="ENV_SENSOR">环境传感器</option>
            <option value="SPRINKLER">喷淋器</option>
            <option value="CAMERA">摄像头</option>
          </select>
        </label>

        <label class="filter-field">
          <span>运行状态</span>
          <select v-model="filters.status" class="select select--sm">
            <option value="">全部状态</option>
            <option value="ONLINE">在线</option>
            <option value="OFFLINE">离线</option>
            <option value="DISABLED">已停用</option>
          </select>
        </label>

        <label class="filter-field filter-field--point">
          <span>所属监测点</span>
          <select v-model="filters.pointId" class="select select--sm">
            <option value="">全部监测点</option>
            <option v-for="point in points" :key="point.id" :value="point.id">
              {{ point.name }}
            </option>
          </select>
        </label>
      </div>
    </section>

    <!-- Device list -->
    <section class="card table-card" aria-label="设备列表">
      <div class="table-card-head">
        <div class="table-card-title">
          <Cpu :size="17" aria-hidden="true" />
          <h2>设备列表</h2>
          <span class="count-pill num">{{ total }} 台</span>
          <span v-if="loading && !initialLoading" class="updating-pill" role="status">
            <RefreshCw :size="11" class="spin" aria-hidden="true" />
            更新中
          </span>
        </div>
        <span v-if="isAdmin" class="table-card-hint">点击设备可查看遥测、命令历史与喷淋控制</span>
        <span v-else class="readonly-chip">
          <LockKeyhole :size="12" aria-hidden="true" />
          只读视图 · 仅管理员可维护设备
        </span>
      </div>

      <div v-if="initialLoading" class="table-skeleton" aria-busy="true" aria-label="正在加载设备列表">
        <div v-for="n in 6" :key="n" class="sk-row">
          <div class="skeleton sk-cell sk-cell--lg" />
          <div class="skeleton sk-cell sk-cell--sm" />
          <div class="skeleton sk-cell sk-cell--md" />
          <div class="skeleton sk-cell sk-cell--sm" />
          <div class="skeleton sk-cell sk-cell--sm" />
        </div>
      </div>

      <ErrorState
        v-else-if="loadError && devices.length === 0"
        :message="loadError"
        retry-label="重新加载"
        @retry="loadDevices()"
      />

      <template v-else>
        <div v-if="loadError" class="inline-alert inline-alert--warning table-warning" role="status">
          <AlertCircle :size="15" aria-hidden="true" />
          <span>刷新设备列表失败：{{ loadError }}</span>
          <button type="button" class="link" @click="loadDevices()">重试</button>
        </div>

        <div v-if="devices.length > 0" class="table-wrap devices-table-wrap">
          <table class="data-table devices-table">
            <thead>
              <tr>
                <th scope="col">设备</th>
                <th scope="col">类型</th>
                <th scope="col">所属监测点</th>
                <th scope="col">启用</th>
                <th scope="col">运行状态</th>
                <th scope="col">执行器</th>
                <th scope="col">最后活跃</th>
                <th scope="col" class="col-action">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="device in devices"
                :key="device.id"
                class="is-clickable"
                :class="{ 'is-selected': drawerOpen && device.id === drawerDeviceId }"
                @click="openDetail(device)"
              >
                <td>
                  <div class="dev-cell">
                    <span class="dev-icon" :class="`dev-icon--${device.type.toLowerCase()}`" aria-hidden="true">
                      <component :is="typeIcon(device.type)" :size="16" />
                    </span>
                    <div class="dev-copy">
                      <button type="button" class="dev-name" @click.stop="openDetail(device)">
                        {{ device.name }}
                      </button>
                      <span class="dev-id mono" :title="device.id">{{ shortId(device.id, 10) }}</span>
                    </div>
                  </div>
                </td>
                <td>{{ deviceTypeLabel(device.type) }}</td>
                <td>
                  <span class="point-cell">{{ device.pointName || shortId(device.pointId) }}</span>
                </td>
                <td>
                  <div v-if="isAdmin" class="enabled-cell">
                    <button
                      type="button"
                      class="switch"
                      :class="{ 'is-on': device.enabled }"
                      role="switch"
                      :aria-checked="device.enabled"
                      :aria-label="`${device.enabled ? '停用' : '启用'}设备 ${device.name}`"
                      :disabled="togglingId === device.id || confirmLoading"
                      @click.stop="toggleEnabled(device)"
                    />
                    <span class="enabled-text">{{ device.enabled ? '已启用' : '已停用' }}</span>
                  </div>
                  <StatusBadge v-else :tone="device.enabled ? 'teal' : 'disabled'" dot>
                    {{ device.enabled ? '已启用' : '已停用' }}
                  </StatusBadge>
                </td>
                <td>
                  <StatusBadge
                    :tone="deviceStatusTone(device.status)"
                    dot
                    :pulse="device.status === 'ONLINE'"
                  >
                    {{ deviceStatusLabel(device.status) }}
                  </StatusBadge>
                </td>
                <td>
                  <template v-if="device.type === 'SPRINKLER'">
                    <span
                      :title="
                        device.actuatorStateAt
                          ? `状态更新 ${formatDateTime(device.actuatorStateAt)}`
                          : '设备尚未上报执行器状态时间'
                      "
                    >
                      <StatusBadge v-if="device.actuatorState === 'SPRAYING'" tone="spraying" dot pulse>
                        <Droplets :size="12" aria-hidden="true" />
                        喷淋中
                      </StatusBadge>
                      <StatusBadge
                        v-else-if="device.actuatorState === 'IDLE'"
                        tone="neutral"
                        dot
                      >
                        待机
                      </StatusBadge>
                      <StatusBadge v-else tone="disabled" dot>未上报</StatusBadge>
                    </span>
                  </template>
                  <span v-else class="muted-dash">—</span>
                </td>
                <td>
                  <span
                    class="last-active num"
                    :title="device.lastActiveAt ? formatDateTime(device.lastActiveAt) : '暂无活跃记录'"
                  >
                    {{ device.lastActiveAt ? formatRelativeTime(device.lastActiveAt, now) : '—' }}
                  </span>
                </td>
                <td class="col-action">
                  <div class="table-actions">
                    <button
                      type="button"
                      class="btn btn--secondary btn--sm"
                      @click.stop="openDetail(device)"
                    >
                      详情
                    </button>
                    <template v-if="isAdmin">
                      <button
                        type="button"
                        class="icon-btn row-icon-btn"
                        title="编辑设备"
                        :aria-label="`编辑设备 ${device.name}`"
                        @click.stop="openEdit(device)"
                      >
                        <Pencil :size="15" aria-hidden="true" />
                      </button>
                      <button
                        type="button"
                        class="icon-btn row-icon-btn"
                        title="重置凭据"
                        :aria-label="`重置设备 ${device.name} 的凭据`"
                        @click.stop="requestReset(device)"
                      >
                        <KeyRound :size="15" aria-hidden="true" />
                      </button>
                      <button
                        type="button"
                        class="icon-btn row-icon-btn row-icon-btn--danger"
                        title="删除设备"
                        :aria-label="`删除设备 ${device.name}`"
                        @click.stop="requestDelete(device)"
                      >
                        <Trash2 :size="15" aria-hidden="true" />
                      </button>
                    </template>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <EmptyState
          v-else-if="hasActiveFilters"
          title="没有符合条件的设备"
          description="尝试切换设备类型、运行状态或监测点，查看其他设备。"
          :icon="Cpu"
        >
          <button type="button" class="btn btn--secondary btn--sm" @click="resetFilters">
            <RotateCcw :size="13" aria-hidden="true" />
            清除全部筛选
          </button>
        </EmptyState>

        <EmptyState
          v-else
          title="暂无设备"
          description="新增环境传感器、喷淋器或摄像头并绑定到监测点，即可开始采集数据与联动控制。"
          :icon="Cpu"
        >
          <button v-if="isAdmin" type="button" class="btn btn--primary btn--sm" @click="openCreate">
            <Plus :size="15" aria-hidden="true" />
            新增第一台设备
          </button>
        </EmptyState>

        <div v-if="total > PAGE_SIZE" class="pagination-wrap">
          <Pagination :page="page" :size="PAGE_SIZE" :total="total" @update:page="changePage" />
        </div>
      </template>
    </section>

    <DeviceFormModal
      :open="formOpen"
      :mode="formMode"
      :device="formDevice"
      :points="points"
      @close="formOpen = false"
      @saved="handleSaved"
    />

    <ConfirmDialog
      :open="Boolean(confirmState)"
      :title="confirmTitle"
      :message="confirmMessage"
      :detail="confirmDetail"
      :confirm-text="confirmText"
      tone="danger"
      :loading="confirmLoading"
      @confirm="executeConfirm"
      @cancel="cancelConfirm"
    />

    <SecretRevealModal
      v-if="secretState"
      :open="Boolean(secretState)"
      :value="secretState.value"
      :kind="secretState.kind"
      :device-name="secretState.deviceName"
      :device-id="secretState.deviceId"
      :device-type="secretState.deviceType"
      @close="closeSecretModal"
    />

    <DeviceDetailDrawer
      :open="drawerOpen"
      :device-id="drawerDeviceId"
      :initial-device="drawerInitialDevice"
      @close="closeDrawer"
      @updated="handleDrawerUpdated"
    />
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

/* Filters */
.filter-card {
  padding: 14px 18px 16px;
  margin-bottom: 16px;
}

.filter-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 11px;
}

.filter-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--text-secondary);
  font-size: 12.5px;
  font-weight: 600;
}

.filter-title svg {
  color: var(--amber);
}

.filter-count {
  padding: 1px 6px;
  border-radius: var(--radius-pill);
  background: var(--amber-soft);
  border: 1px solid var(--amber-border);
  color: var(--amber-text);
  font-size: 10.5px;
  font-weight: 550;
}

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 10px;
}

.filter-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  flex: 1 1 145px;
  min-width: 0;
}

.filter-field > span {
  color: var(--text-muted);
  font-size: 11.5px;
  font-weight: 500;
  line-height: 1.3;
}

.filter-field .select {
  min-height: 34px;
  font-size: 12.5px;
}

.filter-field--point {
  flex: 1.4 1 200px;
}

/* Table card */
.table-card {
  padding: 0;
  overflow: hidden;
}

.table-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding: 15px 18px 13px;
  border-bottom: 1px solid var(--border-subtle);
}

.table-card-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  min-width: 0;
}

.table-card-title > svg {
  color: var(--amber);
}

.table-card-title h2 {
  color: var(--text-primary);
  font-size: 15px;
  font-weight: 600;
  line-height: 1.35;
}

.count-pill {
  padding: 1px 7px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-pill);
  background: rgba(143, 173, 205, 0.07);
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 550;
}

.updating-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--amber-text);
  font-size: 11px;
}

.table-card-hint {
  color: var(--text-muted);
  font-size: 11.5px;
  white-space: nowrap;
}

.readonly-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--text-muted);
  font-size: 11.5px;
  white-space: nowrap;
}

.table-warning {
  margin: 12px 16px 0;
}

.devices-table-wrap {
  border: none;
  border-radius: 0;
  background: transparent;
}

.devices-table {
  min-width: 1040px;
}

.devices-table th:first-child,
.devices-table td:first-child {
  padding-left: 18px;
}

.devices-table th:last-child,
.devices-table td:last-child {
  padding-right: 18px;
}

.devices-table td {
  padding-top: 10px;
  padding-bottom: 10px;
}

.col-action {
  text-align: right;
  width: 176px;
}

.dev-cell {
  display: flex;
  align-items: center;
  gap: 9px;
  min-width: 0;
}

.dev-icon {
  display: grid;
  place-items: center;
  width: 31px;
  height: 31px;
  flex: none;
  border: 1px solid var(--border-subtle);
  border-radius: 8px;
  background: rgba(143, 173, 205, 0.07);
  color: var(--text-secondary);
}

.dev-icon--env_sensor {
  color: var(--amber-text);
  border-color: var(--amber-border);
  background: var(--amber-soft);
}

.dev-icon--sprinkler {
  color: var(--teal-text);
  border-color: var(--teal-border);
  background: var(--teal-soft);
}

.dev-icon--camera {
  color: var(--blue-text);
  border-color: var(--blue-border);
  background: var(--blue-soft);
}

.dev-copy {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.dev-name {
  max-width: 180px;
  padding: 0;
  border: none;
  background: none;
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 600;
  line-height: 1.4;
  text-align: left;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  transition: color var(--speed-fast) ease;
}

.dev-name:hover {
  color: var(--amber-text);
}

.dev-id {
  margin-top: 1px;
  color: var(--text-muted);
  font-size: 10.5px;
  line-height: 1.35;
}

.point-cell {
  display: inline-block;
  max-width: 150px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: middle;
}

.enabled-cell {
  display: inline-flex;
  align-items: center;
  gap: 7px;
}

.enabled-text {
  color: var(--text-secondary);
  font-size: 12px;
  white-space: nowrap;
}

.muted-dash {
  color: var(--text-faint);
}

.last-active {
  color: var(--text-secondary);
  font-size: 12px;
  white-space: nowrap;
}

.table-actions {
  justify-content: flex-end;
}

.row-icon-btn {
  width: 29px;
  height: 29px;
  border-color: var(--border-subtle);
  background: rgba(143, 173, 205, 0.04);
}

.row-icon-btn--danger:hover:not(:disabled) {
  color: var(--red-text);
  border-color: var(--red-border);
  background: var(--red-soft);
}

.devices-table tbody tr.is-selected {
  background: rgba(246, 167, 35, 0.07);
}

.pagination-wrap {
  padding: 4px 18px 14px;
  border-top: 1px solid var(--border-subtle);
}

.pagination-wrap :deep(.pagination) {
  padding-top: 12px;
}

/* Skeleton */
.table-skeleton {
  padding: 16px 18px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.sk-row {
  display: flex;
  align-items: center;
  gap: 18px;
}

.sk-cell {
  height: 14px;
}

.sk-cell--sm {
  width: 8%;
}

.sk-cell--md {
  width: 17%;
}

.sk-cell--lg {
  width: 26%;
}

@media (max-width: 900px) {
  .table-card-hint {
    display: none;
  }
}

@media (max-width: 640px) {
  .filter-card {
    padding: 12px 13px 14px;
  }

  .filter-field {
    flex: 1 1 100%;
  }

  .table-card-head {
    padding: 13px 14px 11px;
  }

  .pagination-wrap {
    padding: 4px 12px 12px;
  }
}
</style>
