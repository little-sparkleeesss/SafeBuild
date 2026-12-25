<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import Hls from 'hls.js'
import {
  AlertCircle,
  Cctv,
  Clock3,
  LoaderCircle,
  LockKeyhole,
  MapPin,
  Play,
  RefreshCw,
  TriangleAlert,
  VideoOff,
} from 'lucide-vue-next'
import { getCameraStream, listDevices } from '@/api'
import type { CameraStreamInfo, Device, WsDeviceStatusData } from '@/api/types'
import { getErrorMessage } from '@/api/http'
import EmptyState from '@/components/ui/EmptyState.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import PageHeader from '@/components/ui/PageHeader.vue'
import StatusBadge from '@/components/ui/StatusBadge.vue'
import { subscribeMonitorEvent } from '@/composables/useMonitorSocket'
import { useResync } from '@/composables/useSync'
import {
  deviceStatusLabel,
  deviceStatusTone,
  formatClock,
  formatDateTime,
  shortId,
} from '@/utils/format'

type PlayerStatus = 'idle' | 'loading' | 'playing' | 'buffering' | 'paused' | 'error' | 'unsupported'
type OfflineKind = 'offline' | 'disabled' | null

const cameras = ref<Device[]>([])
const cameraTotal = ref(0)
const selectedCameraId = ref('')
const initialLoading = ref(true)
const cameraError = ref('')
const refreshing = ref(false)
const lastLoadedAt = ref<number | null>(null)

const streamInfo = ref<CameraStreamInfo | null>(null)
const streamLoading = ref(false)
const streamError = ref('')

const playerStatus = ref<PlayerStatus>('idle')
const playbackError = ref('')
const playerActive = ref(false)
const videoEl = ref<HTMLVideoElement | null>(null)

let hls: Hls | null = null
let cameraSeq = 0
let streamSeq = 0
let playbackSeq = 0
let streamReloadTimer: ReturnType<typeof setTimeout> | null = null
let cameraReloadTimer: ReturnType<typeof setTimeout> | null = null

const selectedCamera = computed(
  () => cameras.value.find((item) => item.id === selectedCameraId.value) ?? null,
)

const offlineKind = computed<OfflineKind>(() => getOfflineKind(streamInfo.value))

const streamPlayable = computed(
  () => Boolean(streamInfo.value) && offlineKind.value === null && !streamLoading.value && !streamError.value,
)

function getOfflineKind(info: CameraStreamInfo | null): OfflineKind {
  if (!info) return null
  if (info.enabled === false || info.status === 'DISABLED') return 'disabled'
  if (info.online === false || info.status === 'OFFLINE') return 'offline'
  return null
}

function resolveStreamUrl(raw: string): string {
  if (!raw) return ''
  try {
    const parsed = new URL(raw, window.location.origin)
    if (parsed.origin !== window.location.origin) return ''
    return `${parsed.pathname}${parsed.search}${parsed.hash}`
  } catch {
    return ''
  }
}

/* ---------- HLS player lifecycle ---------- */
function teardownPlayback(): void {
  playbackSeq += 1
  playerActive.value = false
  if (hls) {
    try {
      hls.destroy()
    } catch {
      // ignore
    }
    hls = null
  }
  const video = videoEl.value
  if (video) {
    try {
      video.pause()
    } catch {
      // ignore
    }
    video.removeAttribute('src')
    try {
      video.load()
    } catch {
      // ignore
    }
  }
}

function destroyPlayer(): void {
  teardownPlayback()
  playerStatus.value = 'idle'
  playbackError.value = ''
}

function attemptPlay(video: HTMLVideoElement): void {
  const promise = video.play()
  if (promise && typeof promise.catch === 'function') {
    promise.catch((error: unknown) => {
      if (!playerActive.value) return
      const name =
        error && typeof error === 'object' && 'name' in error
          ? String((error as { name?: unknown }).name ?? '')
          : ''
      if (name === 'AbortError') return
      playerStatus.value = 'paused'
    })
  }
}

function resumePlayback(): void {
  const video = videoEl.value
  if (!video || !playerActive.value) return
  playerStatus.value = 'loading'
  const promise = video.play()
  if (promise && typeof promise.catch === 'function') {
    promise.catch(() => {
      if (playerActive.value) playerStatus.value = 'paused'
    })
  }
}

function startPlayback(url: string): void {
  teardownPlayback()
  const seq = ++playbackSeq
  playerActive.value = true
  playerStatus.value = 'loading'
  playbackError.value = ''

  const video = videoEl.value
  if (!video) {
    playerActive.value = false
    playerStatus.value = 'error'
    playbackError.value = '播放器初始化失败，请刷新页面后重试。'
    return
  }
  video.muted = true

  if (Hls.isSupported()) {
    const instance = new Hls({
      enableWorker: true,
      lowLatencyMode: true,
      liveSyncDurationCount: 3,
      backBufferLength: 12,
      manifestLoadingMaxRetry: 2,
      levelLoadingMaxRetry: 2,
      fragLoadingMaxRetry: 2,
    })
    hls = instance
    let networkRetries = 0
    let mediaRetries = 0

    instance.on(Hls.Events.MANIFEST_PARSED, () => {
      if (seq !== playbackSeq || !playerActive.value) return
      attemptPlay(video)
    })

    instance.on(Hls.Events.ERROR, (_event, data) => {
      if (seq !== playbackSeq || !playerActive.value) return
      if (!data.fatal) return

      if (data.type === Hls.ErrorTypes.NETWORK_ERROR && networkRetries < 2) {
        networkRetries += 1
        playerStatus.value = 'loading'
        try {
          instance.startLoad()
          return
        } catch {
          // fall through to error state
        }
      }
      if (data.type === Hls.ErrorTypes.MEDIA_ERROR && mediaRetries < 1) {
        mediaRetries += 1
        try {
          instance.recoverMediaError()
          return
        } catch {
          // fall through to error state
        }
      }

      teardownPlayback()
      playerStatus.value = 'error'
      playbackError.value =
        data.type === Hls.ErrorTypes.NETWORK_ERROR
          ? '直播流加载失败，摄像头可能尚未推流或流媒体服务暂不可用。'
          : '直播解码播放失败，请重试或检查摄像头推流质量。'
    })

    try {
      instance.attachMedia(video)
      instance.loadSource(url)
    } catch {
      teardownPlayback()
      playerStatus.value = 'error'
      playbackError.value = '直播播放器初始化失败，请重试。'
    }
  } else if (video.canPlayType('application/vnd.apple.mpegurl')) {
    video.src = url
    attemptPlay(video)
  } else {
    playerActive.value = false
    playerStatus.value = 'unsupported'
    playbackError.value = '当前浏览器不支持 HLS 直播播放，请使用桌面版 Chrome 或 Edge。'
  }
}

function onVideoPlaying(): void {
  if (!playerActive.value) return
  playerStatus.value = 'playing'
  playbackError.value = ''
}

function onVideoWaiting(): void {
  if (!playerActive.value) return
  if (playerStatus.value === 'playing') {
    playerStatus.value = 'buffering'
  }
}

function onVideoError(): void {
  if (!playerActive.value) return
  if (hls) return
  teardownPlayback()
  playerStatus.value = 'error'
  playbackError.value = '直播播放失败，摄像头可能未推流或流媒体服务不可用。'
}

/* ---------- Stream & camera list loading ---------- */
function scheduleStreamReload(): void {
  if (streamReloadTimer) clearTimeout(streamReloadTimer)
  streamReloadTimer = setTimeout(() => {
    streamReloadTimer = null
    void loadStream()
  }, 180)
}

function scheduleCameraReload(): void {
  if (cameraReloadTimer) clearTimeout(cameraReloadTimer)
  cameraReloadTimer = setTimeout(() => {
    cameraReloadTimer = null
    void loadCameras()
  }, 350)
}

async function loadStream(): Promise<void> {
  const id = selectedCameraId.value
  if (!id) return
  const seq = ++streamSeq
  streamInfo.value = null
  streamError.value = ''
  streamLoading.value = true
  destroyPlayer()

  try {
    const info = await getCameraStream(id)
    if (seq !== streamSeq || selectedCameraId.value !== id) return
    streamInfo.value = info
    streamLoading.value = false
    if (getOfflineKind(info) !== null) return

    const url = resolveStreamUrl(info.hlsUrl)
    if (!url) {
      playerStatus.value = 'error'
      playbackError.value = '直播地址无效或不是同源地址，无法播放。'
      return
    }
    await nextTick()
    if (seq !== streamSeq || selectedCameraId.value !== id) return
    startPlayback(url)
  } catch (error) {
    if (seq !== streamSeq) return
    streamLoading.value = false
    streamInfo.value = null
    streamError.value = getErrorMessage(error, '获取直播地址失败，请稍后重试')
    destroyPlayer()
  }
}

async function loadCameras(options: { reloadStream?: boolean } = {}): Promise<void> {
  const seq = ++cameraSeq
  cameraError.value = ''

  try {
    const result = await listDevices({ type: 'CAMERA', page: 1, size: 100 })
    if (seq !== cameraSeq) return
    cameras.value = result.items ?? []
    cameraTotal.value = result.total ?? cameras.value.length
    lastLoadedAt.value = Date.now()
    // 先结束骨架屏，确保播放器 <video> 已挂载后再启动 HLS
    initialLoading.value = false
    await nextTick()

    const exists = cameras.value.some((item) => item.id === selectedCameraId.value)
    if (!exists) {
      selectedCameraId.value = cameras.value[0]?.id ?? ''
      if (selectedCameraId.value) {
        await loadStream()
      } else {
        streamSeq += 1
        streamInfo.value = null
        streamError.value = ''
        streamLoading.value = false
        destroyPlayer()
      }
    } else if (options.reloadStream) {
      await loadStream()
    }
  } catch (error) {
    if (seq !== cameraSeq) return
    cameraError.value = getErrorMessage(error, '加载摄像头列表失败')
  } finally {
    if (seq === cameraSeq) {
      initialLoading.value = false
    }
  }
}

async function resyncAll(): Promise<void> {
  await loadCameras({ reloadStream: true })
}

useResync(resyncAll)

async function manualRefresh(): Promise<void> {
  if (refreshing.value) return
  refreshing.value = true
  try {
    await loadCameras({ reloadStream: true })
  } finally {
    refreshing.value = false
  }
}

function retryInitial(): void {
  initialLoading.value = true
  cameraError.value = ''
  void loadCameras()
}

function retryStream(): void {
  void loadStream()
}

function selectCamera(id: string): void {
  if (!id || id === selectedCameraId.value) return
  selectedCameraId.value = id
  void loadStream()
}

/* ---------- Realtime events ---------- */
function handleDeviceStatus(data: WsDeviceStatusData): void {
  if (!data || !data.deviceId) return
  const index = cameras.value.findIndex((item) => item.id === data.deviceId)
  if (index === -1) {
    scheduleCameraReload()
    if (data.deviceId === selectedCameraId.value) scheduleStreamReload()
    return
  }

  const prev = cameras.value[index]
  if (prev) {
    const pointChanged = Boolean(data.pointId && data.pointId !== prev.pointId)
    cameras.value[index] = {
      ...prev,
      name: data.name || prev.name,
      pointId: data.pointId || prev.pointId,
      enabled: data.enabled,
      status: data.status,
    }
    if (pointChanged) scheduleCameraReload()
  }

  if (data.deviceId === selectedCameraId.value) {
    scheduleStreamReload()
  }
}

const unsubscribers: Array<() => void> = []

onMounted(() => {
  unsubscribers.push(subscribeMonitorEvent('DEVICE_STATUS_CHANGED', handleDeviceStatus))
  void loadCameras()
})

onBeforeUnmount(() => {
  for (const unsubscribe of unsubscribers) unsubscribe()
  unsubscribers.length = 0
  cameraSeq += 1
  streamSeq += 1
  if (streamReloadTimer) {
    clearTimeout(streamReloadTimer)
    streamReloadTimer = null
  }
  if (cameraReloadTimer) {
    clearTimeout(cameraReloadTimer)
    cameraReloadTimer = null
  }
  teardownPlayback()
})

const stageState = computed(() => {
  if (!selectedCamera.value) return 'empty'
  if (streamLoading.value) return 'stream-loading'
  if (streamError.value) return 'stream-error'
  if (offlineKind.value === 'disabled') return 'disabled'
  if (offlineKind.value === 'offline') return 'offline'
  if (!streamInfo.value) return 'waiting'
  if (playerStatus.value === 'unsupported') return 'unsupported'
  if (playerStatus.value === 'error') return 'error'
  if (playerStatus.value === 'paused') return 'paused'
  if (playerStatus.value === 'loading') return 'player-loading'
  return 'active'
})

const playerVideoVisible = computed(
  () =>
    streamPlayable.value &&
    (playerStatus.value === 'playing' ||
      playerStatus.value === 'buffering' ||
      playerStatus.value === 'paused'),
)

const selectedLastActive = computed(
  () => streamInfo.value?.lastActiveAt ?? selectedCamera.value?.lastActiveAt ?? null,
)
</script>

<template>
  <div class="video-page">
    <PageHeader
      title="视频监控"
      subtitle="查看现场摄像头在线状态与 HLS 实时画面；播放地址由后端授权获取，推流密钥不会在页面中展示。"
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
          <RefreshCw :size="14" :class="{ spin: refreshing || initialLoading }" aria-hidden="true" />
          刷新
        </button>
      </template>
    </PageHeader>

    <!-- Initial loading -->
    <div v-if="initialLoading" class="video-skeleton" aria-busy="true" aria-label="正在加载视频监控">
      <div class="card sk-camera-panel">
        <div class="skeleton sk-line sk-line--md" />
        <div class="skeleton sk-block sk-block--item" />
        <div class="skeleton sk-block sk-block--item" />
        <div class="skeleton sk-block sk-block--item" />
      </div>
      <div class="card sk-player-panel">
        <div class="skeleton sk-line sk-line--md" />
        <div class="skeleton sk-block sk-block--player" />
      </div>
    </div>

    <!-- Initial error -->
    <div v-else-if="cameraError && cameras.length === 0" class="card">
      <ErrorState
        :message="cameraError"
        title="摄像头列表加载失败"
        retry-label="重新加载"
        @retry="retryInitial"
      />
    </div>

    <!-- Empty -->
    <div v-else-if="cameras.length === 0 && !cameraError" class="card">
      <EmptyState
        title="暂无摄像头设备"
        description="请管理员在设备管理中新增摄像头并绑定监测点，完成 RTMP 推流后即可在此观看 HLS 直播。"
        :icon="Cctv"
      />
    </div>

    <!-- Content -->
    <template v-else>
      <div v-if="cameraError" class="inline-alert inline-alert--warning video-warning" role="status">
        <AlertCircle :size="15" aria-hidden="true" />
        <span>刷新摄像头列表失败：{{ cameraError }}，当前显示上次数据。</span>
        <button type="button" class="link" @click="manualRefresh">重试</button>
      </div>

      <div class="video-layout">
        <!-- Camera list -->
        <section class="card camera-panel" aria-label="摄像头列表">
          <div class="panel-head">
            <div class="panel-title">
              <Cctv :size="17" aria-hidden="true" />
              <h2>摄像头列表</h2>
              <span class="count-pill num">{{ cameraTotal }} 路</span>
            </div>
            <span class="panel-sub">点击切换画面</span>
          </div>

          <div class="camera-list">
            <button
              v-for="camera in cameras"
              :key="camera.id"
              type="button"
              class="camera-item"
              :class="[
                camera.id === selectedCameraId ? 'is-active' : '',
                `camera-item--${camera.status.toLowerCase()}`,
              ]"
              :aria-pressed="camera.id === selectedCameraId"
              @click="selectCamera(camera.id)"
            >
              <span class="camera-thumb" aria-hidden="true">
                <Cctv :size="21" />
                <span v-if="camera.status === 'ONLINE'" class="thumb-live-dot" />
              </span>
              <span class="camera-info">
                <span class="camera-name">{{ camera.name }}</span>
                <span class="camera-point">
                  <MapPin :size="11" aria-hidden="true" />
                  {{ camera.pointName || shortId(camera.pointId) }}
                </span>
                <span class="camera-id mono" :title="camera.id">ID {{ shortId(camera.id, 8) }}</span>
              </span>
              <StatusBadge
                :tone="deviceStatusTone(camera.status)"
                dot
                :pulse="camera.status === 'ONLINE'"
              >
                {{ deviceStatusLabel(camera.status) }}
              </StatusBadge>
            </button>
          </div>

          <div class="camera-panel-foot">
            <p v-if="cameraTotal > cameras.length">
              当前显示前 {{ cameras.length }} 路摄像头，共 {{ cameraTotal }} 路。
            </p>
            <p>在线状态由推流回调与周期对账更新；停止推流后画面将自动切换为离线状态。</p>
          </div>
        </section>

        <!-- Player -->
        <section class="card player-card" aria-label="实时画面">
          <div class="panel-head player-head">
            <div class="player-head-copy">
              <div class="player-title-row">
                <h2>{{ selectedCamera?.name || '实时画面' }}</h2>
                <StatusBadge
                  v-if="selectedCamera"
                  :tone="deviceStatusTone(selectedCamera.status)"
                  dot
                  :pulse="selectedCamera.status === 'ONLINE'"
                >
                  {{ deviceStatusLabel(selectedCamera.status) }}
                </StatusBadge>
              </div>
              <p class="player-sub">
                <MapPin :size="12" aria-hidden="true" />
                {{ selectedCamera?.pointName || shortId(selectedCamera?.pointId) }}
                <span class="sub-sep">·</span>
                HLS 直播
                <span class="sub-sep">·</span>
                默认静音播放，可在控制条开启声音
              </p>
            </div>
            <button
              type="button"
              class="btn btn--secondary btn--sm"
              :disabled="streamLoading || !selectedCamera"
              title="重新获取直播地址并连接"
              @click="retryStream"
            >
              <RefreshCw :size="13" :class="{ spin: streamLoading || playerStatus === 'loading' }" aria-hidden="true" />
              重连
            </button>
          </div>

          <div class="player-stage">
            <video
              ref="videoEl"
              class="player-video"
              :class="{ 'is-visible': playerVideoVisible }"
              controls
              muted
              playsinline
              preload="metadata"
              @playing="onVideoPlaying"
              @waiting="onVideoWaiting"
              @error="onVideoError"
            />

            <!-- Live badge -->
            <div
              v-if="streamPlayable && (playerStatus === 'playing' || playerStatus === 'buffering')"
              class="live-overlay"
              aria-hidden="true"
            >
              <span class="live-pill"><span class="live-dot" /> LIVE</span>
              <span class="source-pill">HLS</span>
            </div>

            <div v-if="playerStatus === 'buffering'" class="buffering-chip" role="status">
              <LoaderCircle :size="14" class="spin" aria-hidden="true" />
              缓冲中…
            </div>

            <!-- Empty -->
            <div v-if="stageState === 'empty'" class="stage-overlay">
              <span class="stage-icon"><Cctv :size="26" /></span>
              <p class="stage-title">请选择摄像头</p>
              <p class="stage-desc">从左侧列表选择摄像头，查看实时画面。</p>
            </div>

            <!-- Stream loading -->
            <div v-else-if="stageState === 'stream-loading'" class="stage-overlay" role="status">
              <span class="stage-icon stage-icon--loading"><LoaderCircle :size="25" class="spin" /></span>
              <p class="stage-title">正在获取直播地址…</p>
              <p class="stage-desc">正在向后端申请该摄像头的授权播放信息。</p>
            </div>

            <!-- Stream API error -->
            <div v-else-if="stageState === 'stream-error'" class="stage-overlay" role="alert">
              <span class="stage-icon stage-icon--error"><AlertCircle :size="25" /></span>
              <p class="stage-title">无法获取直播地址</p>
              <p class="stage-desc">{{ streamError }}</p>
              <button type="button" class="btn btn--secondary btn--sm" @click="retryStream">
                <RefreshCw :size="13" aria-hidden="true" />
                重试
              </button>
            </div>

            <!-- Disabled -->
            <div v-else-if="stageState === 'disabled'" class="stage-overlay">
              <span class="stage-icon"><LockKeyhole :size="25" /></span>
              <p class="stage-title">摄像头已停用</p>
              <p class="stage-desc">该摄像头已被管理员停用，恢复启用并重新推流后即可观看直播。</p>
              <button type="button" class="btn btn--secondary btn--sm" @click="retryStream">
                <RefreshCw :size="13" aria-hidden="true" />
                重新检测
              </button>
            </div>

            <!-- Offline -->
            <div v-else-if="stageState === 'offline'" class="stage-overlay">
              <span class="stage-icon"><VideoOff :size="26" /></span>
              <p class="stage-title">摄像头当前离线</p>
              <p class="stage-desc">尚未收到有效 RTMP 推流。推流上线后会自动刷新并播放，也可手动重试。</p>
              <button type="button" class="btn btn--secondary btn--sm" @click="retryStream">
                <RefreshCw :size="13" aria-hidden="true" />
                重新检测
              </button>
            </div>

            <!-- Waiting -->
            <div v-else-if="stageState === 'waiting'" class="stage-overlay">
              <span class="stage-icon stage-icon--loading"><LoaderCircle :size="25" class="spin" /></span>
              <p class="stage-title">正在准备播放器…</p>
            </div>

            <!-- Player loading -->
            <div v-else-if="stageState === 'player-loading'" class="stage-overlay" role="status">
              <span class="stage-icon stage-icon--loading"><LoaderCircle :size="25" class="spin" /></span>
              <p class="stage-title">正在连接直播流…</p>
              <p class="stage-desc">等待 HLS 清单与首批视频分片加载。</p>
            </div>

            <!-- Unsupported -->
            <div v-else-if="stageState === 'unsupported'" class="stage-overlay">
              <span class="stage-icon"><TriangleAlert :size="25" /></span>
              <p class="stage-title">浏览器不支持 HLS 直播</p>
              <p class="stage-desc">{{ playbackError || '请使用桌面版 Chrome 或 Edge 观看直播。' }}</p>
            </div>

            <!-- Playback error -->
            <div v-else-if="stageState === 'error'" class="stage-overlay" role="alert">
              <span class="stage-icon stage-icon--error"><AlertCircle :size="25" /></span>
              <p class="stage-title">直播播放失败</p>
              <p class="stage-desc">{{ playbackError || '直播流加载失败，请重试。' }}</p>
              <button type="button" class="btn btn--secondary btn--sm" @click="retryStream">
                <RefreshCw :size="13" aria-hidden="true" />
                重试播放
              </button>
            </div>

            <!-- Autoplay blocked -->
            <div v-else-if="stageState === 'paused'" class="stage-overlay stage-overlay--soft">
              <button type="button" class="big-play-btn" aria-label="继续播放直播" @click="resumePlayback">
                <Play :size="26" aria-hidden="true" />
              </button>
              <p class="stage-title">点击继续播放</p>
              <p class="stage-desc">浏览器阻止了自动播放，点击按钮即可开始观看直播。</p>
            </div>
          </div>

          <div v-if="selectedCamera" class="player-meta">
            <div class="meta-item">
              <span class="meta-label">所属监测点</span>
              <span class="meta-value">{{ selectedCamera.pointName || shortId(selectedCamera.pointId) }}</span>
            </div>
            <div class="meta-item">
              <span class="meta-label">摄像头 ID</span>
              <span class="meta-value mono" :title="selectedCamera.id">{{ selectedCamera.id }}</span>
            </div>
            <div class="meta-item">
              <span class="meta-label">最后活跃</span>
              <span class="meta-value num" :title="selectedLastActive ? formatDateTime(selectedLastActive) : ''">
                {{ selectedLastActive ? formatDateTime(selectedLastActive) : '—' }}
              </span>
            </div>
            <div class="meta-item">
              <span class="meta-label">播放方式</span>
              <span class="meta-value">HLS · 同源网关</span>
            </div>
          </div>

          <div v-if="selectedCamera && streamInfo && offlineKind === null" class="player-foot-note">
            <span class="dot-ok" aria-hidden="true" />
            播放地址由授权接口获取，不包含推流密钥；如画面长时间停留在缓冲状态，请点击右上角“重连”。
          </div>
        </section>
      </div>
    </template>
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

.video-warning {
  margin-bottom: 16px;
}

/* ---------- Layout ---------- */
.video-layout {
  display: grid;
  grid-template-columns: 322px minmax(0, 1fr);
  gap: 18px;
  align-items: start;
}

.camera-panel,
.player-card {
  min-width: 0;
}

.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 15px 18px 13px;
  border-bottom: 1px solid var(--border-subtle);
}

.panel-title {
  display: flex;
  align-items: center;
  gap: 7px;
  min-width: 0;
}

.panel-title > svg {
  color: var(--amber);
}

.panel-title h2 {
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

.panel-sub {
  color: var(--text-muted);
  font-size: 11.5px;
  white-space: nowrap;
}

/* ---------- Camera list ---------- */
.camera-panel {
  overflow: hidden;
}

.camera-list {
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 12px;
  max-height: 560px;
  overflow-y: auto;
}

.camera-item {
  position: relative;
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 10px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: rgba(8, 19, 33, 0.42);
  text-align: left;
  transition:
    border-color var(--speed-fast) ease,
    background-color var(--speed-fast) ease;
}

.camera-item:hover {
  border-color: var(--border-default);
  background: rgba(22, 43, 69, 0.6);
}

.camera-item.is-active {
  border-color: var(--amber-border);
  background: rgba(246, 167, 35, 0.08);
  box-shadow: 0 0 0 1px rgba(246, 167, 35, 0.14);
}

.camera-thumb {
  position: relative;
  display: grid;
  place-items: center;
  width: 46px;
  height: 38px;
  flex: none;
  border: 1px solid var(--border-default);
  border-radius: 8px;
  background:
    linear-gradient(140deg, rgba(104, 183, 255, 0.16), rgba(8, 19, 33, 0.8));
  color: var(--blue-text);
}

.camera-item--online .camera-thumb {
  border-color: var(--teal-border);
  background:
    linear-gradient(140deg, rgba(45, 212, 191, 0.18), rgba(8, 19, 33, 0.85));
  color: var(--teal-text);
}

.camera-item--offline .camera-thumb {
  border-color: var(--red-border);
  background:
    linear-gradient(140deg, rgba(255, 95, 84, 0.14), rgba(8, 19, 33, 0.85));
  color: var(--red-text);
}

.camera-item--disabled .camera-thumb {
  color: var(--text-muted);
  background: rgba(143, 173, 205, 0.06);
}

.thumb-live-dot {
  position: absolute;
  top: 5px;
  right: 5px;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--teal);
  box-shadow: 0 0 0 2px rgba(8, 19, 33, 0.9);
}

.camera-info {
  display: flex;
  flex-direction: column;
  gap: 1px;
  min-width: 0;
  flex: 1;
}

.camera-name {
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 600;
  line-height: 1.4;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.camera-point {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  color: var(--text-muted);
  font-size: 11.5px;
  line-height: 1.4;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.camera-point svg {
  flex: none;
}

.camera-id {
  color: var(--text-faint);
  font-size: 10px;
  line-height: 1.4;
}

.camera-panel-foot {
  padding: 11px 15px;
  border-top: 1px solid var(--border-subtle);
  background: rgba(7, 16, 28, 0.35);
  color: var(--text-muted);
  font-size: 11.5px;
  line-height: 1.6;
}

.camera-panel-foot p + p {
  margin-top: 4px;
}

/* ---------- Player ---------- */
.player-card {
  overflow: hidden;
}

.player-head {
  align-items: flex-start;
}

.player-head-copy {
  min-width: 0;
}

.player-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.player-title-row h2 {
  color: var(--text-primary);
  font-size: 17px;
  font-weight: 650;
  line-height: 1.35;
  letter-spacing: -0.01em;
  overflow-wrap: anywhere;
}

.player-sub {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 4px;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.sub-sep {
  margin: 0 3px;
  color: var(--text-faint);
}

.player-stage {
  position: relative;
  aspect-ratio: 16 / 9;
  margin: 14px 18px 0;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-md);
  background:
    radial-gradient(560px 280px at 50% 10%, rgba(45, 212, 191, 0.07), transparent 70%),
    #030910;
  overflow: hidden;
}

.player-video {
  width: 100%;
  height: 100%;
  object-fit: contain;
  background: #02060c;
  opacity: 0;
  transition: opacity 220ms ease;
}

.player-video.is-visible {
  opacity: 1;
}

.live-overlay {
  position: absolute;
  top: 10px;
  left: 10px;
  z-index: 3;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  pointer-events: none;
}

.live-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 8px;
  border-radius: 5px;
  background: rgba(190, 32, 24, 0.9);
  color: #fff;
  font-family: var(--font-mono);
  font-size: 10.5px;
  font-weight: 500;
  letter-spacing: 0.04em;
  box-shadow: 0 4px 14px rgba(0, 0, 0, 0.35);
}

.live-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #fff;
  animation: live-blink 1.6s ease-in-out infinite;
}

@keyframes live-blink {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.35;
  }
}

.source-pill {
  padding: 3px 7px;
  border-radius: 5px;
  border: 1px solid rgba(255, 255, 255, 0.18);
  background: rgba(4, 10, 18, 0.72);
  color: #dce8f4;
  font-family: var(--font-mono);
  font-size: 10px;
  backdrop-filter: blur(4px);
}

.buffering-chip {
  position: absolute;
  top: 50%;
  left: 50%;
  z-index: 4;
  transform: translate(-50%, -50%);
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 7px 12px;
  border: 1px solid var(--border-default);
  border-radius: var(--radius-pill);
  background: rgba(5, 12, 21, 0.86);
  color: var(--text-secondary);
  font-size: 12px;
  backdrop-filter: blur(6px);
}

.stage-overlay {
  position: absolute;
  inset: 0;
  z-index: 2;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 22px;
  text-align: center;
  background:
    linear-gradient(rgba(143, 173, 205, 0.035) 1px, transparent 1px) 0 0 / 36px 36px,
    linear-gradient(90deg, rgba(143, 173, 205, 0.035) 1px, transparent 1px) 0 0 / 36px 36px,
    radial-gradient(480px 280px at 50% 40%, rgba(21, 48, 78, 0.55), transparent 75%),
    #040b15;
}

.stage-overlay--soft {
  background: rgba(4, 10, 18, 0.72);
  backdrop-filter: blur(2px);
}

.stage-icon {
  display: grid;
  place-items: center;
  width: 52px;
  height: 52px;
  margin-bottom: 2px;
  border: 1px solid var(--border-default);
  border-radius: 14px;
  background: rgba(143, 173, 205, 0.08);
  color: var(--text-secondary);
}

.stage-icon--loading {
  color: var(--teal-text);
  border-color: var(--teal-border);
  background: var(--teal-soft);
}

.stage-icon--error {
  color: var(--red-text);
  border-color: var(--red-border);
  background: var(--red-soft);
}

.stage-title {
  color: var(--text-primary);
  font-size: 15px;
  font-weight: 600;
  line-height: 1.4;
}

.stage-desc {
  max-width: 390px;
  color: var(--text-muted);
  font-size: 12.5px;
  line-height: 1.6;
}

.stage-overlay .btn {
  margin-top: 4px;
}

.big-play-btn {
  display: grid;
  place-items: center;
  width: 62px;
  height: 62px;
  margin-bottom: 4px;
  border: 1px solid var(--amber-border);
  border-radius: 50%;
  background: var(--amber);
  color: var(--amber-ink);
  box-shadow: 0 10px 30px rgba(246, 167, 35, 0.28);
  transition:
    transform var(--speed-fast) ease,
    background-color var(--speed-fast) ease;
}

.big-play-btn:hover {
  transform: scale(1.05);
  background: var(--amber-bright);
}

.big-play-btn svg {
  margin-left: 3px;
}

.player-meta {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px 18px;
  padding: 14px 18px 12px;
}

.meta-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.meta-label {
  color: var(--text-muted);
  font-size: 11px;
}

.meta-value {
  color: var(--text-primary);
  font-size: 12.5px;
  font-weight: 500;
  line-height: 1.45;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.player-foot-note {
  display: flex;
  align-items: flex-start;
  gap: 7px;
  margin: 0 18px 16px;
  padding: 9px 11px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: rgba(8, 19, 33, 0.45);
  color: var(--text-muted);
  font-size: 11.5px;
  line-height: 1.55;
}

.dot-ok {
  width: 6px;
  height: 6px;
  margin-top: 5px;
  flex: none;
  border-radius: 50%;
  background: var(--teal);
}

/* ---------- Skeleton ---------- */
.video-skeleton {
  display: grid;
  grid-template-columns: 322px minmax(0, 1fr);
  gap: 18px;
  align-items: start;
}

.sk-camera-panel,
.sk-player-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 18px;
}

.sk-line {
  height: 14px;
}

.sk-line--md {
  width: 38%;
}

.sk-block {
  border-radius: var(--radius-md);
}

.sk-block--item {
  height: 62px;
}

.sk-block--player {
  aspect-ratio: 16 / 9;
  height: auto;
  margin-top: 4px;
}

@media (max-width: 1040px) {
  .video-layout,
  .video-skeleton {
    grid-template-columns: minmax(0, 1fr);
  }

  .camera-list {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(240px, 1fr));
    max-height: none;
  }
}

@media (max-width: 720px) {
  .camera-list {
    grid-template-columns: minmax(0, 1fr);
    max-height: 240px;
  }

  .panel-head {
    padding: 13px 14px 11px;
  }

  .player-stage {
    margin: 12px 12px 0;
  }

  .player-meta {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    padding: 12px 14px 10px;
  }

  .player-foot-note {
    margin: 0 12px 12px;
  }

  .panel-sub {
    display: none;
  }
}
</style>
