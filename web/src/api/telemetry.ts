import { compactParams, request } from '@/api/http'
import type {
  LatestTelemetry,
  MetricKey,
  TelemetryHistory,
  TelemetryInterval,
} from '@/api/types'

export function getLatestTelemetry(pointId?: string): Promise<{ items: LatestTelemetry[] }> {
  return request<{ items: LatestTelemetry[] }>({
    method: 'GET',
    url: '/telemetry/latest',
    params: compactParams({ pointId }),
  })
}

export interface TelemetryHistoryParams {
  metric?: MetricKey
  from?: number
  to?: number
  interval?: TelemetryInterval
}

export function getTelemetryHistory(
  deviceId: string,
  params: TelemetryHistoryParams = {},
): Promise<TelemetryHistory> {
  return request<TelemetryHistory>({
    method: 'GET',
    url: `/devices/${encodeURIComponent(deviceId)}/telemetry`,
    params: compactParams({ ...params }),
  })
}
