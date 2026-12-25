import type {
  ActuatorState,
  AlarmLevel,
  AlarmStatus,
  AlarmType,
  CommandAction,
  CommandSource,
  CommandStatus,
  DeviceStatus,
  DeviceType,
  MetricKey,
  Role,
  SprayCommand,
} from '@/api/types'

/* ---------- Time ---------- */
function pad(value: number, length = 2): string {
  return String(value).padStart(length, '0')
}

export function formatDateTime(ts?: number | null): string {
  if (ts === undefined || ts === null || !Number.isFinite(ts)) return '—'
  const d = new Date(ts)
  if (Number.isNaN(d.getTime())) return '—'
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}

export function formatShortDateTime(ts?: number | null): string {
  if (ts === undefined || ts === null || !Number.isFinite(ts)) return '—'
  const d = new Date(ts)
  if (Number.isNaN(d.getTime())) return '—'
  return `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}

export function formatClock(ts?: number | null): string {
  if (ts === undefined || ts === null || !Number.isFinite(ts)) return '—'
  const d = new Date(ts)
  if (Number.isNaN(d.getTime())) return '—'
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}

export function formatChartAxisTime(ts: number, rangeMs: number): string {
  const d = new Date(ts)
  if (Number.isNaN(d.getTime())) return ''
  if (rangeMs > 36 * 3600_000) {
    return `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
  }
  if (rangeMs > 3 * 3600_000) {
    return `${pad(d.getHours())}:${pad(d.getMinutes())}`
  }
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}

export function formatRelativeTime(ts: number | null | undefined, now: number): string {
  if (ts === undefined || ts === null || !Number.isFinite(ts)) return '—'
  const diff = now - ts
  if (diff < 0) return formatClock(ts)
  if (diff < 5_000) return '刚刚'
  if (diff < 60_000) return `${Math.floor(diff / 1000)} 秒前`
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)} 分钟前`
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)} 小时前`
  return `${Math.floor(diff / 86_400_000)} 天前`
}

export function formatCountdown(ms: number): string {
  if (!Number.isFinite(ms)) return '—'
  if (ms <= 0) return '即将结束'
  const totalSeconds = Math.ceil(ms / 1000)
  if (totalSeconds < 60) return `${totalSeconds} 秒`
  const minutes = Math.floor(totalSeconds / 60)
  const seconds = totalSeconds % 60
  return `${minutes} 分 ${pad(seconds)} 秒`
}

/* ---------- Numbers / units ---------- */
export interface MetricMeta {
  key: MetricKey
  label: string
  shortLabel: string
  unit: string
  color: string
  decimals: number
}

export const METRICS: MetricMeta[] = [
  { key: 'pm10', label: 'PM10 浓度', shortLabel: 'PM10', unit: 'μg/m³', color: '#ffb547', decimals: 1 },
  { key: 'noise', label: '噪声', shortLabel: '噪声', unit: 'dB(A)', color: '#6cb8ff', decimals: 1 },
  { key: 'temperature', label: '温度', shortLabel: '温度', unit: '℃', color: '#ff8a65', decimals: 1 },
  { key: 'humidity', label: '相对湿度', shortLabel: '湿度', unit: '%RH', color: '#3fe0c5', decimals: 1 },
  { key: 'windSpeed', label: '风速', shortLabel: '风速', unit: 'm/s', color: '#c7daea', decimals: 1 },
]

export const METRIC_META: Record<MetricKey, MetricMeta> = METRICS.reduce(
  (acc, item) => {
    acc[item.key] = item
    return acc
  },
  {} as Record<MetricKey, MetricMeta>,
)

export function isMetricKey(value: string): value is MetricKey {
  return value in METRIC_META
}

export function formatMetricValue(metric: MetricKey, value: number | null | undefined): string {
  if (value === null || value === undefined || !Number.isFinite(value)) return '—'
  return value.toFixed(METRIC_META[metric].decimals)
}

export function formatMetricWithUnit(metric: MetricKey, value: number | null | undefined): string {
  if (value === null || value === undefined || !Number.isFinite(value)) return '—'
  return `${formatMetricValue(metric, value)} ${METRIC_META[metric].unit}`
}

export function formatNumber(value: number | null | undefined, decimals = 1): string {
  if (value === null || value === undefined || !Number.isFinite(value)) return '—'
  return value.toFixed(decimals)
}

export function formatCoordinate(value: number | null | undefined): string {
  if (value === null || value === undefined || !Number.isFinite(value)) return '—'
  const fixed = value.toFixed(1)
  return fixed === '-0.0' ? '0.0' : fixed
}

export function formatPercent(part: number, total: number): string {
  if (!total || total <= 0) return '0%'
  return `${Math.round((part / total) * 100)}%`
}

export function shortId(id?: string | null, length = 8): string {
  if (!id) return '—'
  return id.length <= length ? id : `${id.slice(0, length)}…`
}

export function formatDuration(seconds: number | null | undefined): string {
  if (seconds === null || seconds === undefined || !Number.isFinite(seconds)) return '—'
  return `${seconds} 秒`
}

/* ---------- Domain labels ---------- */
export const ROLE_LABELS: Record<Role, string> = {
  ADMIN: '管理员',
  SAFETY_OPERATOR: '安全员',
}

export const DEVICE_TYPE_LABELS: Record<DeviceType, string> = {
  ENV_SENSOR: '环境传感器',
  SPRINKLER: '喷淋器',
  CAMERA: '摄像头',
}

export const DEVICE_STATUS_LABELS: Record<DeviceStatus, string> = {
  ONLINE: '在线',
  OFFLINE: '离线',
  DISABLED: '已停用',
}

export const ACTUATOR_STATE_LABELS: Record<ActuatorState, string> = {
  IDLE: '待机',
  SPRAYING: '喷淋中',
}

export const ALARM_TYPE_LABELS: Record<AlarmType, string> = {
  DUST_EXCEEDED: '扬尘超限',
  AI_NO_HELMET: '未佩戴安全帽',
}

export const ALARM_SOURCE_LABELS: Record<string, string> = {
  ENV_THRESHOLD: '环境阈值触发',
  AI_VISION: 'AI 视频识别',
  auto: '自动联动',
  manual: '人工下发',
}

export const ALARM_LEVEL_LABELS: Record<AlarmLevel, string> = {
  WARNING: '警告',
  CRITICAL: '严重',
}

export const ALARM_STATUS_LABELS: Record<AlarmStatus, string> = {
  OPEN: '待确认',
  ACKNOWLEDGED: '已确认',
  RESOLVED: '已关闭',
}

export const COMMAND_ACTION_LABELS: Record<CommandAction, string> = {
  SPRAY_ON: '开始喷淋',
  SPRAY_OFF: '停止喷淋',
}

export const COMMAND_STATUS_LABELS: Record<CommandStatus, string> = {
  PENDING: '待发送',
  SENT: '已发送',
  ACKED: '已接受',
  FAILED: '失败',
  TIMEOUT: '超时',
}

export const COMMAND_SOURCE_LABELS: Record<CommandSource, string> = {
  AUTO: '自动联动',
  MANUAL: '人工下发',
}

export const FAILURE_REASON_LABELS: Record<string, string> = {
  DEVICE_OFFLINE: '设备离线',
  DEVICE_DISABLED: '设备已停用',
  WRITE_FAILED: '指令写出失败',
  DEVICE_REJECTED: '设备拒绝执行',
  ACK_TIMEOUT: '设备回执超时',
}

export function deviceTypeLabel(value: string): string {
  return DEVICE_TYPE_LABELS[value as DeviceType] ?? value
}

export function deviceStatusLabel(value: string): string {
  return DEVICE_STATUS_LABELS[value as DeviceStatus] ?? value
}

export function alarmTypeLabel(value: string): string {
  return ALARM_TYPE_LABELS[value as AlarmType] ?? value
}

export function alarmLevelLabel(value: string): string {
  return ALARM_LEVEL_LABELS[value as AlarmLevel] ?? value
}

export function alarmSourceLabel(value: string): string {
  return ALARM_SOURCE_LABELS[value] ?? value
}

export function alarmStatusLabel(value: string): string {
  return ALARM_STATUS_LABELS[value as AlarmStatus] ?? value
}

export function commandStatusLabel(value: string): string {
  return COMMAND_STATUS_LABELS[value as CommandStatus] ?? value
}

export function commandActionLabel(value: string): string {
  return COMMAND_ACTION_LABELS[value as CommandAction] ?? value
}

export function failureReasonLabel(reason?: string | null): string {
  if (!reason) return ''
  const trimmed = reason.trim()
  const match = trimmed.match(/^([A-Z_]+)(.*)$/)
  if (!match) return trimmed
  const [, code, rest] = match
  const label = FAILURE_REASON_LABELS[code]
  if (!label) return trimmed
  const detail = rest.replace(/^[\s:：(\-（]+/, '').replace(/[)）]$/, '').trim()
  return detail ? `${label}：${detail}` : label
}

/* ---------- Commands ---------- */
/**
 * 后端命令 DTO 没有 expectedEndAt 字段。对于已接受的 SPRAY_ON，
 * 按设备回执时间（次选发送/创建时间）+ 时长估算预计结束时间。
 */
export function estimateCommandEnd(command: SprayCommand): number | null {
  if (command.action !== 'SPRAY_ON' || command.status !== 'ACKED') return null
  const duration = command.durationSec
  if (!duration || duration <= 0) return null
  const base = command.ackedAt ?? command.sentAt ?? command.createdAt
  if (!base || !Number.isFinite(base)) return null
  return base + duration * 1000
}

export function commandStatusTone(status: string): string {
  switch (status) {
    case 'ACKED':
      return 'online'
    case 'PENDING':
    case 'SENT':
      return 'acknowledged'
    case 'FAILED':
    case 'TIMEOUT':
      return 'offline'
    default:
      return 'neutral'
  }
}

export function deviceStatusTone(status: string): string {
  switch (status) {
    case 'ONLINE':
      return 'online'
    case 'OFFLINE':
      return 'offline'
    case 'DISABLED':
      return 'disabled'
    default:
      return 'neutral'
  }
}

export function alarmStatusTone(status: string): string {
  switch (status) {
    case 'OPEN':
      return 'open'
    case 'ACKNOWLEDGED':
      return 'acknowledged'
    case 'RESOLVED':
      return 'resolved'
    default:
      return 'neutral'
  }
}

export function alarmLevelTone(level: string): string {
  switch (level) {
    case 'CRITICAL':
      return 'critical'
    case 'WARNING':
      return 'warning'
    default:
      return 'neutral'
  }
}

export function formatBbox(bbox?: number[] | null): string {
  if (!bbox || bbox.length !== 4 || bbox.some((n) => typeof n !== 'number' || !Number.isFinite(n))) {
    return '—'
  }
  return bbox.map((n) => Math.round(n)).join(', ')
}

export function formatConfidence(value?: number | null): string {
  if (value === null || value === undefined || !Number.isFinite(value)) return '—'
  const percent = value <= 1 ? value * 100 : value
  return `${percent.toFixed(1)}%`
}
