export interface ApiEnvelope<T> {
  code: number
  message: string
  data: T
  requestId?: string
}

export interface PageResult<T> {
  items: T[]
  total: number
  page: number
  size: number
}

export type Role = 'ADMIN' | 'SAFETY_OPERATOR'

export interface User {
  id: string
  username: string
  role: Role
}

export interface LoginResponse {
  token: string
  expiresAt: number
  user: User
}

export interface MonitoringPoint {
  id: string
  name: string
  description?: string | null
  x: number
  y: number
  z: number
  deviceCount?: number
  createdAt?: number
  updatedAt?: number
}

export interface MonitoringPointInput {
  name: string
  description?: string
  x: number
  y: number
  z: number
}

export type DeviceType = 'ENV_SENSOR' | 'SPRINKLER' | 'CAMERA'
export type DeviceStatus = 'ONLINE' | 'OFFLINE' | 'DISABLED'
export type ActuatorState = 'IDLE' | 'SPRAYING'

export interface Device {
  id: string
  name: string
  type: DeviceType
  pointId: string
  pointName?: string
  enabled: boolean
  status: DeviceStatus
  lastActiveAt?: number | null
  actuatorState?: ActuatorState | null
  actuatorStateAt?: number | null
  createdAt?: number
  updatedAt?: number
}

export interface DeviceCreateInput {
  name: string
  type: DeviceType
  pointId: string
  enabled?: boolean
}

export interface DevicePatchInput {
  name?: string
  pointId?: string
  enabled?: boolean
}

export interface DeviceCredentialsResult {
  device?: Device
  secret?: string
  streamKey?: string
}

export interface TelemetryMetrics {
  pm10: number
  noise: number
  temperature: number
  humidity: number
  windSpeed: number
}

export type MetricKey = keyof TelemetryMetrics
export type TelemetryInterval = 'raw' | '1m' | '5m'

export interface LatestTelemetry {
  pointId: string
  deviceId: string
  ts: number
  receivedAt: number
  metrics: TelemetryMetrics
}

export interface TelemetrySample {
  ts: number
  value: number
}

export interface TelemetryHistory {
  deviceId: string
  metric: MetricKey
  interval: TelemetryInterval
  from: number
  to: number
  points: TelemetrySample[]
}

export type AlarmType = 'DUST_EXCEEDED' | 'AI_NO_HELMET'
export type AlarmSource = 'ENV_THRESHOLD' | 'AI_VISION'
export type AlarmLevel = 'WARNING' | 'CRITICAL'
export type AlarmStatus = 'OPEN' | 'ACKNOWLEDGED' | 'RESOLVED'

export interface DustSample {
  deviceId: string
  ts: number
  receivedAt?: number
  pm10: number
}

export interface AlarmEvidence {
  threshold?: number
  consecutiveCount?: number
  pm10?: number
  samples?: DustSample[]
  commandIds?: string[]
  cameraId?: string
  type?: string
  eventId?: string
  confidence?: number
  bbox?: number[]
  snapshotUrl?: string
  eventTs?: number
}

export type CommandAction = 'SPRAY_ON' | 'SPRAY_OFF'
export type CommandSource = 'AUTO' | 'MANUAL'
export type CommandStatus = 'PENDING' | 'SENT' | 'ACKED' | 'FAILED' | 'TIMEOUT'

export interface SprayCommand {
  id: string
  deviceId: string
  deviceName?: string
  pointId?: string
  action: CommandAction
  durationSec?: number | null
  source: CommandSource
  alarmId?: string | null
  status: CommandStatus
  failureReason?: string | null
  createdAt: number
  sentAt?: number | null
  ackedAt?: number | null
  finishedAt?: number | null
  updatedAt?: number
}

export interface Alarm {
  id: string
  type: AlarmType
  source: AlarmSource
  level: AlarmLevel
  status: AlarmStatus
  pointId: string
  pointName: string
  deviceId: string
  deviceName: string
  triggeredAt: number
  createdAt: number
  acknowledgedAt?: number | null
  acknowledgedBy?: string | null
  resolvedAt?: number | null
  resolvedBy?: string | null
  resolveNote?: string | null
  evidence: AlarmEvidence
  snapshotUrl?: string | null
  commands?: SprayCommand[]
}

export interface PointDeviceSummary {
  total: number
  online: number
  offline: number
  disabled: number
}

export interface DashboardPoint {
  id: string
  name: string
  description?: string | null
  x: number
  y: number
  z: number
  latest: LatestTelemetry | null
  activeAlarmCount: number
  deviceSummary: PointDeviceSummary
}

export interface DashboardSprinkler {
  deviceId: string
  name: string
  pointId: string
  pointName: string
  status: DeviceStatus
  online: boolean
  actuatorState: ActuatorState | null
  actuatorStateAt?: number | null
}

export interface DashboardOverview {
  points: DashboardPoint[]
  deviceSummary: PointDeviceSummary
  activeAlarmCount: number
  recentAlarms: Alarm[]
  sprinklers: DashboardSprinkler[]
}

export interface CameraStreamInfo {
  deviceId: string
  name: string
  pointId: string
  pointName: string
  online: boolean
  enabled: boolean
  status: DeviceStatus
  hlsUrl: string
  lastActiveAt?: number | null
}

/* WebSocket payloads */
export interface WsTelemetryData {
  deviceId: string
  pointId: string
  ts: number
  receivedAt: number
  metrics: TelemetryMetrics
}

export interface WsDeviceStatusData {
  deviceId: string
  pointId: string
  name: string
  enabled: boolean
  status: DeviceStatus
  actuatorState?: ActuatorState | null
}

export interface WsActuatorStateData {
  deviceId: string
  pointId: string
  state: ActuatorState
  at: number
}

export interface WsEvent<T = unknown> {
  type: string
  ts: number
  data: T
}
