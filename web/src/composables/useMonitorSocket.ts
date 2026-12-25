import { reactive } from 'vue'
import type {
  Alarm,
  DeviceStatus,
  SprayCommand,
  WsActuatorStateData,
  WsDeviceStatusData,
  WsEvent,
  WsTelemetryData,
} from '@/api/types'

export interface MonitorEventMap {
  TELEMETRY_UPDATED: WsTelemetryData
  DEVICE_STATUS_CHANGED: WsDeviceStatusData
  ALARM_CREATED: Alarm
  ALARM_UPDATED: Alarm
  COMMAND_UPDATED: SprayCommand
  ACTUATOR_STATE_CHANGED: WsActuatorStateData
}

export type MonitorEventName = keyof MonitorEventMap

export type MonitorSocketStatus =
  | 'idle'
  | 'connecting'
  | 'reconnecting'
  | 'connected'
  | 'disconnected'
  | 'auth_failed'

export interface MonitorSocketState {
  status: MonitorSocketStatus
  attempts: number
  nextRetryAt: number | null
  lastMessageAt: number | null
  lastAuthAt: number | null
  browserOnline: boolean
  lastError: string
  closeCode: number | null
}

export const monitorState = reactive<MonitorSocketState>({
  status: 'idle',
  attempts: 0,
  nextRetryAt: null,
  lastMessageAt: null,
  lastAuthAt: null,
  browserOnline: typeof navigator === 'undefined' ? true : navigator.onLine,
  lastError: '',
  closeCode: null,
})

type AnyHandler = (event: { type: string; ts: number; data: unknown }) => void
type ResyncHandler = () => void | Promise<void>
type RawHandler = (data: unknown, ts: number) => void

const listeners = new Map<string, Set<RawHandler>>()
const anyListeners = new Set<AnyHandler>()
const resyncListeners = new Set<ResyncHandler>()

const MAX_BACKOFF_MS = 15_000
const AUTH_TIMEOUT_MS = 5_000

let socket: WebSocket | null = null
let authTimer: ReturnType<typeof setTimeout> | null = null
let reconnectTimer: ReturnType<typeof setTimeout> | null = null
let authTimedOut = false
let desired = false
let currentToken = ''
let hasConnectedOnce = false
let attempts = 0
let browserListenersAttached = false

const MONITOR_EVENT_NAMES: ReadonlySet<string> = new Set<MonitorEventName>([
  'TELEMETRY_UPDATED',
  'DEVICE_STATUS_CHANGED',
  'ALARM_CREATED',
  'ALARM_UPDATED',
  'COMMAND_UPDATED',
  'ACTUATOR_STATE_CHANGED',
])

function clearAuthTimer(): void {
  if (authTimer) {
    clearTimeout(authTimer)
    authTimer = null
  }
}

function clearReconnectTimer(): void {
  if (reconnectTimer) {
    clearTimeout(reconnectTimer)
    reconnectTimer = null
  }
}

function clearTimers(): void {
  clearAuthTimer()
  clearReconnectTimer()
  monitorState.nextRetryAt = null
}

function emit(name: MonitorEventName, data: unknown, ts: number): void {
  const set = listeners.get(name)
  if (set) {
    for (const handler of set) {
      try {
        handler(data, ts)
      } catch (error) {
        console.error(`[monitor-ws] 事件处理器异常（${name}）`, error)
      }
    }
  }
  const event: WsEvent<unknown> = { type: name, ts, data }
  for (const handler of anyListeners) {
    try {
      handler(event)
    } catch (error) {
      console.error('[monitor-ws] 通用事件处理器异常', error)
    }
  }
}

function emitResync(): void {
  for (const handler of resyncListeners) {
    try {
      const result = handler()
      if (result && typeof (result as Promise<void>).catch === 'function') {
        ;(result as Promise<void>).catch((error) => {
          console.error('[monitor-ws] 重连后数据同步失败', error)
        })
      }
    } catch (error) {
      console.error('[monitor-ws] 重连后数据同步失败', error)
    }
  }
}

function scheduleReconnect(reason: string): void {
  if (!desired || !currentToken) return

  const online = typeof navigator === 'undefined' ? true : navigator.onLine
  monitorState.browserOnline = online
  if (!online) {
    monitorState.status = 'disconnected'
    monitorState.lastError = '网络已离线'
    monitorState.nextRetryAt = null
    return
  }

  clearReconnectTimer()
  attempts += 1
  monitorState.attempts = attempts
  monitorState.lastError = reason

  const base = Math.min(MAX_BACKOFF_MS, 1000 * 2 ** Math.min(attempts - 1, 4))
  const jitter = Math.floor(Math.random() * 300)
  const delay = base + jitter
  monitorState.nextRetryAt = Date.now() + delay
  monitorState.status = 'reconnecting'

  reconnectTimer = setTimeout(() => {
    reconnectTimer = null
    openSocket()
  }, delay)
}

function detachSocket(ws: WebSocket): void {
  ws.onopen = null
  ws.onmessage = null
  ws.onerror = null
  ws.onclose = null
}

function openSocket(): void {
  if (!desired || !currentToken) return
  if (typeof navigator !== 'undefined' && !navigator.onLine) {
    monitorState.browserOnline = false
    monitorState.status = 'disconnected'
    monitorState.lastError = '网络已离线'
    return
  }
  if (typeof window === 'undefined' || typeof WebSocket === 'undefined') {
    monitorState.status = 'disconnected'
    monitorState.lastError = '当前环境不支持 WebSocket'
    return
  }
  if (socket && (socket.readyState === WebSocket.OPEN || socket.readyState === WebSocket.CONNECTING)) {
    return
  }

  clearAuthTimer()
  const isReconnect = hasConnectedOnce || attempts > 0
  monitorState.status = isReconnect ? 'reconnecting' : 'connecting'
  monitorState.browserOnline = true

  const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:'
  const url = `${protocol}//${window.location.host}/ws/v1/monitor`
  authTimedOut = false

  let ws: WebSocket
  try {
    ws = new WebSocket(url)
  } catch (error) {
    monitorState.lastError = '无法创建实时连接'
    console.error('[monitor-ws] 创建连接失败', error)
    scheduleReconnect('无法创建实时连接')
    return
  }
  socket = ws

  ws.onopen = () => {
    if (socket !== ws) return
    authTimedOut = false
    try {
      ws.send(JSON.stringify({ type: 'AUTH', token: currentToken }))
    } catch (error) {
      console.error('[monitor-ws] 发送鉴权消息失败', error)
      authTimedOut = true
      try {
        ws.close()
      } catch {
        // ignore
      }
      return
    }
    clearAuthTimer()
    authTimer = setTimeout(() => {
      if (socket !== ws || monitorState.status === 'connected') return
      authTimedOut = true
      monitorState.lastError = '实时连接鉴权超时'
      try {
        ws.close()
      } catch {
        // ignore
      }
    }, AUTH_TIMEOUT_MS)
  }

  ws.onmessage = (event) => {
    if (socket !== ws) return
    void handleRawMessage(event.data, ws)
  }

  ws.onerror = () => {
    if (socket !== ws) return
    if (!monitorState.lastError) monitorState.lastError = '实时连接异常'
  }

  ws.onclose = (event) => {
    if (socket !== ws) return
    socket = null
    clearAuthTimer()
    monitorState.closeCode = typeof event.code === 'number' && event.code > 0 ? event.code : null

    if (!desired) {
      monitorState.status = 'disconnected'
      return
    }
    if (event.code === 4001) {
      desired = false
      monitorState.status = 'auth_failed'
      monitorState.lastError = '实时连接鉴权失败，请重新登录'
      monitorState.nextRetryAt = null
      return
    }

    const wasConnected = monitorState.status === 'connected'
    if (authTimedOut) {
      scheduleReconnect('实时连接鉴权超时')
    } else if (wasConnected) {
      scheduleReconnect('实时连接已断开')
    } else {
      scheduleReconnect(monitorState.lastError || '实时服务暂时不可用')
    }
  }
}

async function handleRawMessage(raw: unknown, ws: WebSocket): Promise<void> {
  let text = ''
  if (typeof raw === 'string') {
    text = raw
  } else if (typeof Blob !== 'undefined' && raw instanceof Blob) {
    try {
      text = await raw.text()
    } catch {
      return
    }
  } else if (raw instanceof ArrayBuffer) {
    text = new TextDecoder().decode(raw)
  } else {
    return
  }
  if (socket !== ws) return

  let parsed: unknown
  try {
    parsed = JSON.parse(text)
  } catch {
    return
  }
  if (!parsed || typeof parsed !== 'object') return
  const message = parsed as Partial<WsEvent<unknown>>
  if (typeof message.type !== 'string') return
  const ts = typeof message.ts === 'number' && Number.isFinite(message.ts) ? message.ts : Date.now()

  if (message.type === 'AUTH_OK') {
    clearAuthTimer()
    authTimedOut = false
    const isResync = hasConnectedOnce || attempts > 0
    hasConnectedOnce = true
    attempts = 0
    monitorState.attempts = 0
    monitorState.nextRetryAt = null
    monitorState.lastError = ''
    monitorState.closeCode = null
    monitorState.lastMessageAt = Date.now()
    monitorState.lastAuthAt = ts > 0 ? ts : Date.now()
    monitorState.status = 'connected'
    if (isResync) {
      emitResync()
    }
    return
  }

  if (!MONITOR_EVENT_NAMES.has(message.type)) {
    return
  }

  monitorState.lastMessageAt = Date.now()
  emit(message.type as MonitorEventName, message.data ?? {}, ts)
}

function handleBrowserOnline(): void {
  monitorState.browserOnline = true
  if (!desired || !currentToken) return
  if (!socket) {
    clearReconnectTimer()
    openSocket()
  }
}

function handleBrowserOffline(): void {
  monitorState.browserOnline = false
  clearReconnectTimer()
  clearAuthTimer()
  const ws = socket
  socket = null
  if (ws) {
    detachSocket(ws)
    try {
      ws.close()
    } catch {
      // ignore
    }
  }
  if (desired) {
    monitorState.status = 'disconnected'
    monitorState.lastError = '网络已离线'
    monitorState.nextRetryAt = null
  }
}

function attachBrowserListeners(): void {
  if (browserListenersAttached || typeof window === 'undefined') return
  browserListenersAttached = true
  window.addEventListener('online', handleBrowserOnline)
  window.addEventListener('offline', handleBrowserOffline)
}

export function connectMonitorSocket(token: string): void {
  if (!token) return
  attachBrowserListeners()

  const tokenChanged = token !== currentToken
  const wasAuthFailed = monitorState.status === 'auth_failed'

  if (tokenChanged) {
    currentToken = token
    hasConnectedOnce = false
    attempts = 0
    monitorState.attempts = 0
    monitorState.lastError = ''
    monitorState.closeCode = null
  } else if (wasAuthFailed) {
    hasConnectedOnce = false
    attempts = 0
    monitorState.attempts = 0
    monitorState.lastError = ''
    monitorState.closeCode = null
  }

  desired = true

  if (
    !tokenChanged &&
    !wasAuthFailed &&
    socket &&
    (socket.readyState === WebSocket.OPEN || socket.readyState === WebSocket.CONNECTING)
  ) {
    return
  }

  clearTimers()
  if (socket) {
    const old = socket
    socket = null
    detachSocket(old)
    try {
      old.close(1000)
    } catch {
      // ignore
    }
  }
  openSocket()
}

export function disconnectMonitorSocket(): void {
  desired = false
  currentToken = ''
  hasConnectedOnce = false
  attempts = 0
  authTimedOut = false
  clearTimers()
  const ws = socket
  socket = null
  if (ws) {
    detachSocket(ws)
    try {
      ws.close(1000)
    } catch {
      // ignore
    }
  }
  monitorState.status = 'idle'
  monitorState.attempts = 0
  monitorState.nextRetryAt = null
  monitorState.lastError = ''
  monitorState.closeCode = null
}

export function reconnectMonitorSocket(): void {
  if (!currentToken) return
  const token = currentToken
  disconnectMonitorSocket()
  connectMonitorSocket(token)
}

export function subscribeMonitorEvent<K extends MonitorEventName>(
  type: K,
  handler: (data: MonitorEventMap[K], ts: number) => void,
): () => void {
  let set = listeners.get(type)
  if (!set) {
    set = new Set()
    listeners.set(type, set)
  }
  const rawHandler: RawHandler = (data, ts) => handler(data as MonitorEventMap[K], ts)
  set.add(rawHandler)
  return () => {
    const current = listeners.get(type)
    if (!current) return
    current.delete(rawHandler)
    if (current.size === 0) listeners.delete(type)
  }
}

export function subscribeMonitorAny(handler: AnyHandler): () => void {
  anyListeners.add(handler)
  return () => {
    anyListeners.delete(handler)
  }
}

export function onMonitorResync(handler: ResyncHandler): () => void {
  resyncListeners.add(handler)
  return () => {
    resyncListeners.delete(handler)
  }
}

export function useMonitorSocket() {
  return {
    state: monitorState,
    connect: connectMonitorSocket,
    disconnect: disconnectMonitorSocket,
    reconnect: reconnectMonitorSocket,
    subscribe: subscribeMonitorEvent,
    subscribeAny: subscribeMonitorAny,
    onResync: onMonitorResync,
  }
}

/** WebSocket DEVICE_STATUS_CHANGED 里的状态是字符串，此辅助保持类型完整。 */
export function normalizeDeviceStatus(status: string): DeviceStatus {
  if (status === 'ONLINE' || status === 'OFFLINE' || status === 'DISABLED') return status
  return 'OFFLINE'
}
