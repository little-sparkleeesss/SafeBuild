import { request } from '@/api/http'
import type { CameraStreamInfo, DashboardOverview } from '@/api/types'

export function getDashboardOverview(): Promise<DashboardOverview> {
  return request<DashboardOverview>({ method: 'GET', url: '/dashboard/overview' })
}

export function getCameraStream(deviceId: string): Promise<CameraStreamInfo> {
  return request<CameraStreamInfo>({
    method: 'GET',
    url: `/cameras/${encodeURIComponent(deviceId)}/stream`,
  })
}
