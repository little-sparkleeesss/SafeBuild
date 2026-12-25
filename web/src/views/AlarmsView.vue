<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  AlertCircle,
  BellOff,
  BellRing,
  Clock3,
  Filter,
  RefreshCw,
  RotateCcw,
} from 'lucide-vue-next'
import { listAlarms, listMonitoringPoints, type AlarmListParams } from '@/api'
import type {
  Alarm,
  AlarmLevel,
  AlarmStatus,
  AlarmType,
  MonitoringPoint,
  PageResult,
} from '@/api/types'
import { getErrorMessage } from '@/api/http'
import AlarmDetailDrawer from '@/components/alarms/AlarmDetailDrawer.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import PageHeader from '@/components/ui/PageHeader.vue'
import Pagination from '@/components/ui/Pagination.vue'
import StatusBadge from '@/components/ui/StatusBadge.vue'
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
  formatClock,
  formatConfidence,
  formatDateTime,
  formatMetricWithUnit,
  formatShortDateTime,
} from '@/utils/format'

type RangeFilterKey = 'all' | '1h' | '24h' | '7d' | '30d' | 'custom'

interface FilterState {
  level: '' | AlarmLevel
  type: '' | AlarmType
  status: '' | AlarmStatus
  pointId: string
  rangeKey: RangeFilterKey
  fromLocal: string
  toLocal: string
}

const RANGE_OPTIONS: Array<{ key: RangeFilterKey; label: string }> = [
  { key: 'all', label: '全部时间' },
  { key: '1h', label: '近 1 小时' },
  { key: '24h', label: '近 24 小时' },
  { key: '7d', label: '近 7 天' },
  { key: '30d', label: '近 30 天' },
  { key: 'custom', label: '自定义时间段' },
]

const RANGE_MS: Partial<Record<RangeFilterKey, number>> = {
  '1h': 60 * 60_000,
  '24h': 24 * 60 * 60_000,
  '7d': 7 * 24 * 60 * 60_000,
  '30d': 30 * 24 * 60 * 60_000,
}

const PAGE_SIZE = 10

const route = useRoute()
const router = useRouter()

const filters = reactive<FilterState>({
  level: '',
  type: '',
  status: '',
  pointId: '',
  rangeKey: 'all',
  fromLocal: '',
  toLocal: '',
})

const filterError = ref('')
const points = ref<MonitoringPoint[]>([])
const alarms = ref<Alarm[]>([])
const total = ref(0)
const page = ref(1)
const loading = ref(false)
const initialLoading = ref(true)
const loadError = ref('')
const refreshing = ref(false)
const lastLoadedAt = ref<number | null>(null)

const drawerOpen = ref(false)
const drawerAlarmId = ref<string | null>(null)
const drawerInitialAlarm = ref<Alarm | null>(null)

let listSeq = 0
let filterTimer: ReturnType<typeof setTimeout> | null = null
let liveTimer: ReturnType<typeof setTimeout> | null = null

const hasActiveFilters = computed(
  () =>
    Boolean(filters.level) ||
    Boolean(filters.type) ||
    Boolean(filters.status) ||
    Boolean(filters.pointId) ||
    filters.rangeKey !== 'all',
)

function resolveTimeRange(): { from?: number; to?: number } | null {
  filterError.value = ''
  if (filters.rangeKey === 'all') return {}
  if (filters.rangeKey === 'custom') {
    let from: number | undefined
    let to: number | undefined
    if (filters.fromLocal) {
      const ts = new Date(filters.fromLocal).getTime()
      if (!Number.isFinite(ts)) {
        filterError.value = '开始时间格式无效，请重新选择。'
        return null
      }
      from = ts
    }
    if (filters.toLocal) {
      const ts = new Date(filters.toLocal).getTime()
      if (!Number.isFinite(ts)) {
        filterError.value = '结束时间格式无效，请重新选择。'
        return null
      }
      to = ts
    }
    if (from !== undefined && to !== undefined && from > to) {
      filterError.value = '开始时间不能晚于结束时间，请调整自定义时间段。'
      return null
    }
    return {
      ...(from !== undefined ? { from } : {}),
      ...(to !== undefined ? { to } : {}),
    }
  }
  const ms = RANGE_MS[filters.rangeKey]
  if (!ms) return {}
  const to = Date.now()
  return { from: to - ms, to }
}

async function loadPoints(): Promise<void> {
  try {
    const result = await listMonitoringPoints({ page: 1, size: 100 })
    points.value = result.items ?? []
  } catch {
    // 点位筛选为附加能力，加载失败不阻断报警列表
  }
}

async function loadAlarms(): Promise<void> {
  const timeRange = resolveTimeRange()
  if (timeRange === null) {
    loading.value = false
    initialLoading.value = false
    return
  }

  const seq = ++listSeq
  const requestedPage = page.value
  loading.value = true
  loadError.value = ''

  const params: AlarmListParams = {
    page: requestedPage,
    size: PAGE_SIZE,
  }
  if (filters.level) params.level = filters.level
  if (filters.type) params.type = filters.type
  if (filters.status) params.status = filters.status
  if (filters.pointId) params.pointId = filters.pointId
  if (timeRange.from !== undefined) params.from = timeRange.from
  if (timeRange.to !== undefined) params.to = timeRange.to

  try {
    const result: PageResult<Alarm> = await listAlarms(params)
    if (seq !== listSeq) return
    const nextTotal = Number(result.total ?? 0)
    const maxPage = Math.max(1, Math.ceil(nextTotal / PAGE_SIZE))
    if (requestedPage > maxPage && nextTotal > 0) {
      page.value = 1
      void loadAlarms()
      return
    }
    alarms.value = result.items ?? []
    total.value = nextTotal
    lastLoadedAt.value = Date.now()
  } catch (error) {
    if (seq !== listSeq) return
    loadError.value = getErrorMessage(error, '加载报警列表失败')
  } finally {
    if (seq === listSeq) {
      loading.value = false
      initialLoading.value = false
    }
  }
}

async function resyncAll(): Promise<void> {
  await Promise.allSettled([loadPoints(), loadAlarms()])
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

function queueFilterApply(): void {
  if (filterTimer) clearTimeout(filterTimer)
  filterTimer = setTimeout(() => {
    filterTimer = null
    page.value = 1
    void loadAlarms()
  }, 180)
}

watch(
  () => ({ ...filters }),
  () => {
    queueFilterApply()
  },
  { deep: true },
)

function resetFilters(): void {
  filters.level = ''
  filters.type = ''
  filters.status = ''
  filters.pointId = ''
  filters.rangeKey = 'all'
  filters.fromLocal = ''
  filters.toLocal = ''
  filterError.value = ''
}

function changePage(nextPage: number): void {
  if (nextPage === page.value) return
  page.value = nextPage
  void loadAlarms()
}

function summaryMain(alarm: Alarm): string {
  if (alarm.type === 'DUST_EXCEEDED') {
    const value = alarm.evidence?.pm10
    return typeof value === 'number' ? formatMetricWithUnit('pm10', value) : '—'
  }
  const confidence = alarm.evidence?.confidence
  return typeof confidence === 'number' ? formatConfidence(confidence) : '—'
}

function summarySub(alarm: Alarm): string {
  if (alarm.type === 'DUST_EXCEEDED') {
    const threshold = alarm.evidence?.threshold
    return typeof threshold === 'number' ? `阈值 ${formatMetricWithUnit('pm10', threshold)}` : '阈值 —'
  }
  const label = alarm.evidence?.type
  return label === 'NO_HELMET' || label === 'AI_NO_HELMET' ? 'NO_HELMET · 抓拍留证' : 'AI 识别证据'
}

function openAlarm(alarm: Alarm): void {
  drawerInitialAlarm.value = alarm
  drawerAlarmId.value = alarm.id
  drawerOpen.value = true
  if (route.query.alarmId !== alarm.id) {
    void router.replace({ query: { ...route.query, alarmId: alarm.id } })
  }
}

function closeDrawer(): void {
  drawerOpen.value = false
  if (route.query.alarmId !== undefined) {
    const query = { ...route.query }
    delete query.alarmId
    void router.replace({ query })
  }
}

function handleDrawerUpdated(updated: Alarm): void {
  const index = alarms.value.findIndex((item) => item.id === updated.id)
  if (index !== -1) {
    const prev = alarms.value[index]
    if (prev) {
      alarms.value[index] = {
        ...prev,
        ...updated,
        commands: updated.commands?.length ? updated.commands : prev.commands,
      }
    }
  }
  scheduleLiveReload(260)
}

watch(
  () => route.query.alarmId,
  (value) => {
    const id = typeof value === 'string' && value ? value : ''
    if (id) {
      if (!drawerOpen.value || drawerAlarmId.value !== id) {
        drawerInitialAlarm.value = alarms.value.find((item) => item.id === id) ?? null
        drawerAlarmId.value = id
        drawerOpen.value = true
      }
    } else if (drawerOpen.value) {
      drawerOpen.value = false
    }
  },
  { immediate: true },
)

function scheduleLiveReload(delay = 320): void {
  if (liveTimer) clearTimeout(liveTimer)
  liveTimer = setTimeout(() => {
    liveTimer = null
    void loadAlarms()
  }, delay)
}

const unsubscribers: Array<() => void> = []

onMounted(() => {
  unsubscribers.push(
    subscribeMonitorEvent('ALARM_CREATED', (alarm) => {
      if (alarm?.id) {
        toast.warning(
          `${alarmTypeLabel(alarm.type)} · ${alarmLevelLabel(alarm.level)}（${alarm.pointName || '未知点位'}）`,
          '收到新报警',
        )
      }
      scheduleLiveReload()
    }),
    subscribeMonitorEvent('ALARM_UPDATED', () => {
      scheduleLiveReload(260)
    }),
  )
  void loadPoints()
  void loadAlarms()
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
  <div class="alarms-page">
    <PageHeader
      title="报警中心"
      subtitle="集中查看扬尘与 AI 报警，核实固定证据并完成确认、关闭处置。"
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
      </template>
    </PageHeader>

    <!-- Filters -->
    <section class="card filter-card" aria-label="报警筛选">
      <div class="filter-head">
        <div class="filter-title">
          <Filter :size="15" aria-hidden="true" />
          <span>筛选条件</span>
          <span v-if="hasActiveFilters" class="filter-count">已启用</span>
        </div>
        <button
          type="button"
          class="btn btn--ghost btn--sm"
          :disabled="!hasActiveFilters && filters.rangeKey === 'all'"
          @click="resetFilters"
        >
          <RotateCcw :size="13" aria-hidden="true" />
          重置筛选
        </button>
      </div>

      <div class="filter-bar">
        <label class="filter-field">
          <span>报警级别</span>
          <select v-model="filters.level" class="select select--sm">
            <option value="">全部级别</option>
            <option value="WARNING">警告</option>
            <option value="CRITICAL">严重</option>
          </select>
        </label>

        <label class="filter-field">
          <span>报警类型</span>
          <select v-model="filters.type" class="select select--sm">
            <option value="">全部类型</option>
            <option value="DUST_EXCEEDED">扬尘超限</option>
            <option value="AI_NO_HELMET">未佩戴安全帽</option>
          </select>
        </label>

        <label class="filter-field">
          <span>处理状态</span>
          <select v-model="filters.status" class="select select--sm">
            <option value="">全部状态</option>
            <option value="OPEN">待确认</option>
            <option value="ACKNOWLEDGED">已确认</option>
            <option value="RESOLVED">已关闭</option>
          </select>
        </label>

        <label class="filter-field filter-field--point">
          <span>监测点</span>
          <select v-model="filters.pointId" class="select select--sm">
            <option value="">全部监测点</option>
            <option v-for="point in points" :key="point.id" :value="point.id">
              {{ point.name }}
            </option>
          </select>
        </label>

        <label class="filter-field filter-field--range">
          <span>触发时间</span>
          <select v-model="filters.rangeKey" class="select select--sm">
            <option v-for="option in RANGE_OPTIONS" :key="option.key" :value="option.key">
              {{ option.label }}
            </option>
          </select>
        </label>
      </div>

      <div v-if="filters.rangeKey === 'custom'" class="custom-range">
        <label class="filter-field filter-field--date">
          <span>开始时间</span>
          <input v-model="filters.fromLocal" type="datetime-local" class="input input--sm" step="1" />
        </label>
        <span class="date-sep" aria-hidden="true">至</span>
        <label class="filter-field filter-field--date">
          <span>结束时间</span>
          <input v-model="filters.toLocal" type="datetime-local" class="input input--sm" step="1" />
        </label>
        <span class="custom-hint">按报警触发时间过滤，留空表示不限</span>
      </div>

      <div v-if="filterError" class="inline-alert inline-alert--error filter-error" role="alert">
        <AlertCircle :size="15" aria-hidden="true" />
        <span>{{ filterError }}</span>
      </div>
    </section>

    <!-- Table card -->
    <section class="card table-card" aria-label="报警记录">
      <div class="table-card-head">
        <div class="table-card-title">
          <BellRing :size="17" aria-hidden="true" />
          <h2>报警记录</h2>
          <span class="count-pill num">{{ total }} 条</span>
          <span v-if="loading && !initialLoading" class="updating-pill" role="status">
            <RefreshCw :size="11" class="spin" aria-hidden="true" />
            更新中
          </span>
        </div>
        <span class="table-card-hint">点击任意报警行查看固定证据与关联喷淋命令</span>
      </div>

      <div v-if="initialLoading" class="table-skeleton" aria-busy="true" aria-label="正在加载报警列表">
        <div v-for="n in 6" :key="n" class="sk-row">
          <div class="skeleton sk-cell sk-cell--sm" />
          <div class="skeleton sk-cell sk-cell--md" />
          <div class="skeleton sk-cell sk-cell--lg" />
          <div class="skeleton sk-cell sk-cell--md" />
          <div class="skeleton sk-cell sk-cell--sm" />
        </div>
      </div>

      <ErrorState
        v-else-if="loadError && alarms.length === 0"
        :message="loadError"
        retry-label="重新加载"
        @retry="loadAlarms()"
      />

      <template v-else>
        <div v-if="loadError" class="inline-alert inline-alert--warning table-warning" role="status">
          <AlertCircle :size="15" aria-hidden="true" />
          <span>刷新报警列表失败：{{ loadError }}</span>
          <button type="button" class="link" @click="loadAlarms()">重试</button>
        </div>

        <div v-if="alarms.length > 0" class="table-wrap alarms-table-wrap">
          <table class="data-table alarms-table">
            <thead>
              <tr>
                <th scope="col">级别</th>
                <th scope="col">类型与来源</th>
                <th scope="col">监测点 / 设备</th>
                <th scope="col">触发摘要</th>
                <th scope="col">状态</th>
                <th scope="col">触发时间</th>
                <th scope="col" class="col-action">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="alarm in alarms"
                :key="alarm.id"
                class="is-clickable"
                :class="{ 'is-selected': alarm.id === drawerAlarmId && drawerOpen }"
                @click="openAlarm(alarm)"
              >
                <td>
                  <StatusBadge
                    :tone="alarmLevelTone(alarm.level)"
                    dot
                    :pulse="alarm.level === 'CRITICAL' && alarm.status !== 'RESOLVED'"
                  >
                    {{ alarmLevelLabel(alarm.level) }}
                  </StatusBadge>
                </td>
                <td>
                  <div class="cell-primary">{{ alarmTypeLabel(alarm.type) }}</div>
                  <div class="cell-muted">{{ alarmSourceLabel(alarm.source) }}</div>
                </td>
                <td>
                  <div class="cell-primary">{{ alarm.pointName || '—' }}</div>
                  <div class="cell-muted">{{ alarm.deviceName || '—' }}</div>
                </td>
                <td>
                  <div class="cell-strong" :class="{ 'dust-value': alarm.type === 'DUST_EXCEEDED' }">
                    {{ summaryMain(alarm) }}
                  </div>
                  <div class="cell-muted">{{ summarySub(alarm) }}</div>
                </td>
                <td>
                  <StatusBadge :tone="alarmStatusTone(alarm.status)" dot>
                    {{ alarmStatusLabel(alarm.status) }}
                  </StatusBadge>
                </td>
                <td>
                  <div class="cell-strong time-main num">{{ formatShortDateTime(alarm.triggeredAt) }}</div>
                  <div class="cell-muted num">{{ formatDateTime(alarm.triggeredAt).slice(0, 10) }}</div>
                </td>
                <td class="col-action">
                  <button
                    type="button"
                    class="btn btn--secondary btn--sm"
                    @click.stop="openAlarm(alarm)"
                  >
                    查看详情
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <EmptyState
          v-else-if="hasActiveFilters"
          title="没有符合条件的报警"
          description="尝试放宽筛选条件或切换时间范围，查看其他报警记录。"
          :icon="BellOff"
        >
          <button type="button" class="btn btn--secondary btn--sm" @click="resetFilters">
            <RotateCcw :size="13" aria-hidden="true" />
            清除全部筛选
          </button>
        </EmptyState>

        <EmptyState
          v-else
          title="暂无报警记录"
          description="当前系统尚未产生报警。当出现扬尘超限或未佩戴安全帽识别结果时，会实时出现在这里。"
          :icon="BellOff"
        />

        <div v-if="total > PAGE_SIZE" class="pagination-wrap">
          <Pagination :page="page" :size="PAGE_SIZE" :total="total" @update:page="changePage" />
        </div>
      </template>
    </section>

    <AlarmDetailDrawer
      :open="drawerOpen"
      :alarm-id="drawerAlarmId"
      :initial-alarm="drawerInitialAlarm"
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

/* ---------- Filters ---------- */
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
  flex: 1 1 132px;
  min-width: 0;
}

.filter-field > span {
  color: var(--text-muted);
  font-size: 11.5px;
  font-weight: 500;
  line-height: 1.3;
}

.filter-field .select,
.filter-field .input {
  min-height: 34px;
  font-size: 12.5px;
}

.filter-field--point {
  flex: 1.2 1 160px;
}

.filter-field--range {
  flex: 1.1 1 145px;
}

.filter-field--date {
  flex: 0 1 220px;
}

.custom-range {
  display: flex;
  align-items: flex-end;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 11px;
  padding-top: 11px;
  border-top: 1px dashed var(--border-subtle);
}

.date-sep {
  padding-bottom: 8px;
  color: var(--text-faint);
  font-size: 12px;
}

.custom-hint {
  padding-bottom: 8px;
  color: var(--text-faint);
  font-size: 11.5px;
}

.filter-error {
  margin-top: 11px;
}

/* ---------- Table card ---------- */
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

.table-card-title svg {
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

.table-warning {
  margin: 12px 16px 0;
}

.alarms-table-wrap {
  border: none;
  border-radius: 0;
  background: transparent;
}

.alarms-table {
  min-width: 960px;
}

.alarms-table th:first-child,
.alarms-table td:first-child {
  padding-left: 18px;
}

.alarms-table th:last-child,
.alarms-table td:last-child {
  padding-right: 18px;
}

.alarms-table .col-action {
  text-align: right;
  width: 104px;
}

.alarms-table .dust-value {
  color: var(--amber-text);
}

.alarms-table .time-main {
  font-size: 12.5px;
  white-space: nowrap;
}

.alarms-table tbody tr.is-selected {
  background: rgba(246, 167, 35, 0.08);
}

.pagination-wrap {
  padding: 4px 18px 14px;
  border-top: 1px solid var(--border-subtle);
}

.pagination-wrap :deep(.pagination) {
  padding-top: 12px;
}

/* ---------- Skeleton ---------- */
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
    flex: 1 1 calc(50% - 6px);
  }

  .filter-field--point,
  .filter-field--range {
    flex: 1 1 100%;
  }

  .filter-field--date {
    flex: 1 1 100%;
  }

  .custom-range {
    gap: 8px;
  }

  .date-sep {
    display: none;
  }

  .table-card-head {
    padding: 13px 14px 11px;
  }

  .pagination-wrap {
    padding: 4px 12px 12px;
  }
}
</style>
