<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import {
  AlertCircle,
  Clock3,
  Cpu,
  LockKeyhole,
  MapPin,
  MapPinned,
  Pencil,
  Plus,
  RefreshCw,
  Trash2,
  X,
} from 'lucide-vue-next'
import { deleteMonitoringPoint, listMonitoringPoints } from '@/api'
import type { MonitoringPoint, PageResult } from '@/api/types'
import { getErrorMessage } from '@/api/http'
import PointFormModal from '@/components/points/PointFormModal.vue'
import ConfirmDialog from '@/components/ui/ConfirmDialog.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import PageHeader from '@/components/ui/PageHeader.vue'
import Pagination from '@/components/ui/Pagination.vue'
import { isAdmin } from '@/composables/useAuth'
import { useResync } from '@/composables/useSync'
import { toast } from '@/composables/useToast'
import { formatClock, formatCoordinate, formatDateTime, shortId } from '@/utils/format'

const PAGE_SIZE = 10

const points = ref<MonitoringPoint[]>([])
const total = ref(0)
const page = ref(1)
const loading = ref(false)
const initialLoading = ref(true)
const loadError = ref('')
const actionError = ref('')
const refreshing = ref(false)
const lastLoadedAt = ref<number | null>(null)

const formOpen = ref(false)
const formMode = ref<'create' | 'edit'>('create')
const formPoint = ref<MonitoringPoint | null>(null)

const deleteTarget = ref<MonitoringPoint | null>(null)
const deleteLoading = ref(false)

let listSeq = 0

const deleteMessage = computed(() =>
  deleteTarget.value ? `确定删除监测点「${deleteTarget.value.name}」？` : '',
)

const deleteDetail = computed(() => {
  const target = deleteTarget.value
  if (!target) return ''
  const count = target.deviceCount ?? 0
  if (count > 0) {
    return `该点位当前仍绑定 ${count} 台设备，删除会被服务端拒绝；请先在设备管理中解绑或删除设备。`
  }
  return '删除后该点位不再出现在监控看板、筛选条件与三维现场中；仍绑定未删除设备时无法删除。'
})

async function loadPoints(): Promise<void> {
  const seq = ++listSeq
  const requestedPage = page.value
  loading.value = true
  loadError.value = ''
  try {
    const result: PageResult<MonitoringPoint> = await listMonitoringPoints({
      page: requestedPage,
      size: PAGE_SIZE,
    })
    if (seq !== listSeq) return
    const nextTotal = Number(result.total ?? 0)
    const maxPage = Math.max(1, Math.ceil(nextTotal / PAGE_SIZE))
    if (requestedPage > maxPage && nextTotal > 0) {
      page.value = 1
      void loadPoints()
      return
    }
    points.value = result.items ?? []
    total.value = nextTotal
    lastLoadedAt.value = Date.now()
  } catch (error) {
    if (seq !== listSeq) return
    loadError.value = getErrorMessage(error, '加载监测点失败')
  } finally {
    if (seq === listSeq) {
      loading.value = false
      initialLoading.value = false
    }
  }
}

async function manualRefresh(): Promise<void> {
  if (refreshing.value) return
  refreshing.value = true
  actionError.value = ''
  try {
    await loadPoints()
  } finally {
    refreshing.value = false
  }
}

useResync(async () => {
  await Promise.allSettled([loadPoints()])
})

function changePage(nextPage: number): void {
  if (nextPage === page.value) return
  page.value = nextPage
  void loadPoints()
}

function openCreate(): void {
  formMode.value = 'create'
  formPoint.value = null
  formOpen.value = true
}

function openEdit(point: MonitoringPoint): void {
  formMode.value = 'edit'
  formPoint.value = point
  formOpen.value = true
}

function handleSaved(point: MonitoringPoint): void {
  actionError.value = ''
  toast.success(
    formMode.value === 'create'
      ? `监测点「${point.name}」已创建`
      : `监测点「${point.name}」已更新`,
  )
  if (formMode.value === 'create') {
    page.value = 1
  }
  void loadPoints()
}

function requestDelete(point: MonitoringPoint): void {
  actionError.value = ''
  deleteTarget.value = point
}

function cancelDelete(): void {
  if (deleteLoading.value) return
  deleteTarget.value = null
}

async function confirmDelete(): Promise<void> {
  const target = deleteTarget.value
  if (!target || deleteLoading.value) return
  deleteLoading.value = true
  try {
    await deleteMonitoringPoint(target.id)
    deleteTarget.value = null
    actionError.value = ''
    toast.success(`监测点「${target.name}」已删除`)
    if (points.value.length === 1 && page.value > 1) {
      page.value -= 1
    }
    await loadPoints()
  } catch (error) {
    const reason = getErrorMessage(error, '删除监测点失败，请稍后重试')
    actionError.value = `无法删除监测点「${target.name}」：${reason}`
    toast.error(reason, '删除监测点失败')
    deleteTarget.value = null
    void loadPoints()
  } finally {
    deleteLoading.value = false
  }
}

onMounted(() => {
  void loadPoints()
})

onBeforeUnmount(() => {
  listSeq += 1
})
</script>

<template>
  <div class="points-page">
    <PageHeader
      title="监测点管理"
      subtitle="维护工地现场监测点位与三维坐标，设备绑定到监测点后即可汇聚遥测、报警与三维定位。"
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
          新增监测点
        </button>
      </template>
    </PageHeader>

    <div v-if="actionError" class="inline-alert inline-alert--error action-alert" role="alert">
      <AlertCircle :size="17" aria-hidden="true" />
      <div class="action-alert-copy">
        <strong>操作未完成</strong>
        <p>{{ actionError }}</p>
      </div>
      <button type="button" class="icon-btn action-alert-close" aria-label="关闭错误提示" @click="actionError = ''">
        <X :size="15" aria-hidden="true" />
      </button>
    </div>

    <section class="card list-card" aria-label="监测点列表">
      <div class="list-card-head">
        <div class="list-title">
          <MapPinned :size="17" aria-hidden="true" />
          <h2>监测点列表</h2>
          <span class="count-pill num">{{ total }} 个点位</span>
          <span v-if="loading && !initialLoading" class="updating-pill" role="status">
            <RefreshCw :size="11" class="spin" aria-hidden="true" />
            更新中
          </span>
        </div>
        <span v-if="isAdmin" class="list-hint">删除仍绑定设备的监测点会返回冲突，请先处理设备</span>
        <span v-else class="readonly-chip">
          <LockKeyhole :size="12" aria-hidden="true" />
          只读视图 · 仅管理员可维护监测点
        </span>
      </div>

      <div v-if="initialLoading" class="table-skeleton" aria-busy="true" aria-label="正在加载监测点列表">
        <div v-for="n in 5" :key="n" class="sk-row">
          <div class="skeleton sk-cell sk-cell--lg" />
          <div class="skeleton sk-cell sk-cell--xl" />
          <div class="skeleton sk-cell sk-cell--sm" />
          <div class="skeleton sk-cell sk-cell--md" />
        </div>
      </div>

      <ErrorState
        v-else-if="loadError && points.length === 0"
        :message="loadError"
        retry-label="重新加载"
        @retry="loadPoints()"
      />

      <template v-else>
        <div v-if="loadError" class="inline-alert inline-alert--warning list-warning" role="status">
          <AlertCircle :size="15" aria-hidden="true" />
          <span>刷新监测点列表失败：{{ loadError }}</span>
          <button type="button" class="link" @click="loadPoints()">重试</button>
        </div>

        <div v-if="points.length > 0" class="table-wrap points-table-wrap">
          <table class="data-table points-table">
            <thead>
              <tr>
                <th scope="col">监测点名称与说明</th>
                <th scope="col">三维坐标（米，+Y 向上）</th>
                <th scope="col">绑定设备</th>
                <th scope="col">最近更新</th>
                <th v-if="isAdmin" scope="col" class="col-action">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="point in points" :key="point.id">
                <td>
                  <div class="point-name-row">
                    <span class="point-mark" aria-hidden="true"><MapPin :size="15" /></span>
                    <div class="point-copy">
                      <div class="point-name">{{ point.name }}</div>
                      <div class="point-desc" :title="point.description || ''">
                        {{ point.description || '暂无说明' }}
                      </div>
                    </div>
                  </div>
                </td>
                <td>
                  <div class="coord-group" aria-label="监测点三维坐标">
                    <span class="coord-chip">
                      <em>X</em>
                      <span class="num">{{ formatCoordinate(point.x) }}</span>
                    </span>
                    <span class="coord-chip">
                      <em>Y</em>
                      <span class="num">{{ formatCoordinate(point.y) }}</span>
                    </span>
                    <span class="coord-chip">
                      <em>Z</em>
                      <span class="num">{{ formatCoordinate(point.z) }}</span>
                    </span>
                    <span class="coord-unit">m</span>
                  </div>
                </td>
                <td>
                  <span class="device-count" :class="{ 'has-devices': (point.deviceCount ?? 0) > 0 }">
                    <Cpu :size="13" aria-hidden="true" />
                    <span class="num">{{ point.deviceCount ?? 0 }}</span> 台
                  </span>
                </td>
                <td>
                  <div class="update-cell num">
                    {{ point.updatedAt ? formatDateTime(point.updatedAt) : '—' }}
                  </div>
                  <div class="point-id mono" :title="point.id">ID {{ shortId(point.id, 8) }}</div>
                </td>
                <td v-if="isAdmin" class="col-action">
                  <div class="table-actions">
                    <button
                      type="button"
                      class="btn btn--secondary btn--sm"
                      @click="openEdit(point)"
                    >
                      <Pencil :size="13" aria-hidden="true" />
                      编辑
                    </button>
                    <button
                      type="button"
                      class="btn btn--danger-ghost btn--sm"
                      @click="requestDelete(point)"
                    >
                      <Trash2 :size="13" aria-hidden="true" />
                      删除
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <EmptyState
          v-else
          title="暂无监测点"
          description="创建工地内的监测点位并填写三维坐标，随后即可将环境传感器、喷淋器与摄像头绑定到点位。"
          :icon="MapPinned"
        >
          <button v-if="isAdmin" type="button" class="btn btn--primary btn--sm" @click="openCreate">
            <Plus :size="15" aria-hidden="true" />
            新增第一个监测点
          </button>
          <p v-else class="empty-readonly-note">当前账号为安全员，仅可查看监测点，请联系管理员创建。</p>
        </EmptyState>

        <div v-if="total > PAGE_SIZE" class="pagination-wrap">
          <Pagination :page="page" :size="PAGE_SIZE" :total="total" @update:page="changePage" />
        </div>

        <div class="list-foot-note">
          <span>坐标说明：X 与 Z 决定监测点在三维现场中的水平位置，Y 轴向上；设备绑定后沿用所属监测点位置。</span>
        </div>
      </template>
    </section>

    <PointFormModal
      :open="formOpen"
      :mode="formMode"
      :point="formPoint"
      @close="formOpen = false"
      @saved="handleSaved"
    />

    <ConfirmDialog
      :open="Boolean(deleteTarget)"
      title="删除监测点"
      :message="deleteMessage"
      :detail="deleteDetail"
      confirm-text="删除监测点"
      tone="danger"
      :loading="deleteLoading"
      @confirm="confirmDelete"
      @cancel="cancelDelete"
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

.action-alert {
  align-items: flex-start;
  margin-bottom: 16px;
  padding: 12px 14px;
}

.action-alert-copy {
  flex: 1;
  min-width: 0;
}

.action-alert-copy strong {
  display: block;
  font-size: 13px;
  font-weight: 650;
}

.action-alert-copy p {
  margin-top: 2px;
  color: var(--text-secondary);
  font-size: 12.5px;
  line-height: 1.55;
  overflow-wrap: anywhere;
}

.action-alert-close {
  flex: none;
  width: 28px;
  height: 28px;
  margin: -2px -4px 0 0;
}

.list-card {
  padding: 0;
  overflow: hidden;
}

.list-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding: 15px 18px 13px;
  border-bottom: 1px solid var(--border-subtle);
}

.list-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  min-width: 0;
}

.list-title > svg {
  color: var(--amber);
}

.list-title h2 {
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

.list-hint {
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

.list-warning {
  margin: 12px 16px 0;
}

.points-table-wrap {
  border: none;
  border-radius: 0;
  background: transparent;
}

.points-table {
  min-width: 860px;
}

.points-table th:first-child,
.points-table td:first-child {
  padding-left: 18px;
}

.points-table th:last-child,
.points-table td:last-child {
  padding-right: 18px;
}

.points-table td {
  padding-top: 13px;
  padding-bottom: 13px;
}

.point-name-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  min-width: 0;
}

.point-mark {
  display: grid;
  place-items: center;
  width: 31px;
  height: 31px;
  flex: none;
  margin-top: 1px;
  border: 1px solid var(--amber-border);
  border-radius: 8px;
  background: var(--amber-soft);
  color: var(--amber-text);
}

.point-copy {
  min-width: 0;
}

.point-name {
  color: var(--text-primary);
  font-size: 13.5px;
  font-weight: 600;
  line-height: 1.4;
  overflow-wrap: anywhere;
}

.point-desc {
  margin-top: 2px;
  max-width: 280px;
  color: var(--text-muted);
  font-size: 11.5px;
  line-height: 1.5;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.coord-group {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
}

.coord-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 7px;
  border: 1px solid var(--border-subtle);
  border-radius: 5px;
  background: rgba(8, 19, 33, 0.55);
  color: var(--text-primary);
  font-size: 12px;
  line-height: 1.5;
  white-space: nowrap;
}

.coord-chip em {
  color: var(--amber-text);
  font-family: var(--font-mono);
  font-size: 10px;
  font-style: normal;
  font-weight: 500;
}

.coord-unit {
  color: var(--text-faint);
  font-size: 10.5px;
}

.device-count {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 8px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-pill);
  background: rgba(143, 173, 205, 0.06);
  color: var(--text-muted);
  font-size: 11.5px;
  font-weight: 550;
  white-space: nowrap;
}

.device-count.has-devices {
  color: var(--teal-text);
  border-color: var(--teal-border);
  background: var(--teal-soft);
}

.update-cell {
  color: var(--text-secondary);
  font-size: 12px;
  white-space: nowrap;
}

.point-id {
  margin-top: 2px;
  color: var(--text-muted);
  font-size: 10.5px;
}

.col-action {
  text-align: right;
  width: 160px;
}

.table-actions {
  justify-content: flex-end;
}

.pagination-wrap {
  padding: 4px 18px 14px;
  border-top: 1px solid var(--border-subtle);
}

.pagination-wrap :deep(.pagination) {
  padding-top: 12px;
}

.list-foot-note {
  padding: 11px 18px;
  border-top: 1px solid var(--border-subtle);
  background: rgba(7, 16, 28, 0.35);
  color: var(--text-muted);
  font-size: 11.5px;
  line-height: 1.55;
}

.empty-readonly-note {
  margin-top: 4px;
  color: var(--text-muted);
  font-size: 12px;
}

/* Skeleton */
.table-skeleton {
  padding: 16px 18px;
  display: flex;
  flex-direction: column;
  gap: 16px;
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
  width: 16%;
}

.sk-cell--lg {
  width: 24%;
}

.sk-cell--xl {
  width: 36%;
}

@media (max-width: 900px) {
  .list-hint {
    display: none;
  }
}

@media (max-width: 640px) {
  .list-card-head {
    padding: 13px 14px 11px;
    align-items: flex-start;
    flex-direction: column;
    gap: 6px;
  }

  .readonly-chip {
    white-space: normal;
  }

  .pagination-wrap {
    padding: 4px 12px 12px;
  }

  .list-foot-note {
    padding: 10px 14px;
  }
}
</style>
