import { compactParams, request } from '@/api/http'
import type { MonitoringPoint, MonitoringPointInput, PageResult } from '@/api/types'

export interface PointListParams {
  page?: number
  size?: number
}

export function listMonitoringPoints(params: PointListParams = {}): Promise<PageResult<MonitoringPoint>> {
  return request<PageResult<MonitoringPoint>>({
    method: 'GET',
    url: '/monitoring-points',
    params: compactParams({ ...params }),
  })
}

export function getMonitoringPoint(id: string): Promise<MonitoringPoint> {
  return request<MonitoringPoint>({ method: 'GET', url: `/monitoring-points/${encodeURIComponent(id)}` })
}

export function createMonitoringPoint(payload: MonitoringPointInput): Promise<MonitoringPoint> {
  return request<MonitoringPoint>({ method: 'POST', url: '/monitoring-points', data: payload })
}

export function updateMonitoringPoint(
  id: string,
  payload: Partial<MonitoringPointInput>,
): Promise<MonitoringPoint> {
  return request<MonitoringPoint>({
    method: 'PATCH',
    url: `/monitoring-points/${encodeURIComponent(id)}`,
    data: payload,
  })
}

export function deleteMonitoringPoint(id: string): Promise<void> {
  return request<void>({ method: 'DELETE', url: `/monitoring-points/${encodeURIComponent(id)}` })
}
