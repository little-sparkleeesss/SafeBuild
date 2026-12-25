import { compactParams, request } from '@/api/http'
import type { Alarm, AlarmLevel, AlarmStatus, AlarmType, PageResult } from '@/api/types'

export interface AlarmListParams {
  level?: AlarmLevel
  type?: AlarmType
  source?: string
  status?: AlarmStatus
  pointId?: string
  from?: number
  to?: number
  page?: number
  size?: number
}

export function listAlarms(params: AlarmListParams = {}): Promise<PageResult<Alarm>> {
  return request<PageResult<Alarm>>({
    method: 'GET',
    url: '/alarms',
    params: compactParams({ ...params }),
  })
}

export function getAlarm(id: string): Promise<Alarm> {
  return request<Alarm>({ method: 'GET', url: `/alarms/${encodeURIComponent(id)}` })
}

export function acknowledgeAlarm(id: string, note?: string): Promise<Alarm> {
  const body = note && note.trim() ? { note: note.trim() } : {}
  return request<Alarm>({
    method: 'POST',
    url: `/alarms/${encodeURIComponent(id)}/acknowledge`,
    data: body,
  })
}

export function resolveAlarm(id: string, note?: string): Promise<Alarm> {
  const body = note && note.trim() ? { note: note.trim() } : {}
  return request<Alarm>({
    method: 'POST',
    url: `/alarms/${encodeURIComponent(id)}/resolve`,
    data: body,
  })
}
