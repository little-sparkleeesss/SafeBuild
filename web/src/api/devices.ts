import { compactParams, request } from '@/api/http'
import type {
  CommandAction,
  Device,
  DeviceCreateInput,
  DeviceCredentialsResult,
  DevicePatchInput,
  DeviceStatus,
  DeviceType,
  PageResult,
  SprayCommand,
} from '@/api/types'

export interface DeviceListParams {
  pointId?: string
  type?: DeviceType
  enabled?: boolean
  status?: DeviceStatus
  page?: number
  size?: number
}

export function listDevices(params: DeviceListParams = {}): Promise<PageResult<Device>> {
  return request<PageResult<Device>>({
    method: 'GET',
    url: '/devices',
    params: compactParams({ ...params }),
  })
}

export function getDevice(id: string): Promise<Device> {
  return request<Device>({ method: 'GET', url: `/devices/${encodeURIComponent(id)}` })
}

export function createDevice(payload: DeviceCreateInput): Promise<DeviceCredentialsResult> {
  return request<DeviceCredentialsResult>({ method: 'POST', url: '/devices', data: payload })
}

export function updateDevice(id: string, payload: DevicePatchInput): Promise<Device> {
  return request<Device>({ method: 'PATCH', url: `/devices/${encodeURIComponent(id)}`, data: payload })
}

export function deleteDevice(id: string): Promise<void> {
  return request<void>({ method: 'DELETE', url: `/devices/${encodeURIComponent(id)}` })
}

export function resetDeviceCredentials(id: string): Promise<DeviceCredentialsResult> {
  return request<DeviceCredentialsResult>({
    method: 'POST',
    url: `/devices/${encodeURIComponent(id)}/credentials/reset`,
  })
}

export function listDeviceCommands(
  deviceId: string,
  params: { page?: number; size?: number } = {},
): Promise<PageResult<SprayCommand>> {
  return request<PageResult<SprayCommand>>({
    method: 'GET',
    url: `/devices/${encodeURIComponent(deviceId)}/commands`,
    params: compactParams({ ...params }),
  })
}

export function createDeviceCommand(
  deviceId: string,
  payload: { action: CommandAction; durationSec?: number },
): Promise<SprayCommand> {
  return request<SprayCommand>({
    method: 'POST',
    url: `/devices/${encodeURIComponent(deviceId)}/commands`,
    data: payload,
  })
}

export function getCommand(id: string): Promise<SprayCommand> {
  return request<SprayCommand>({ method: 'GET', url: `/commands/${encodeURIComponent(id)}` })
}
