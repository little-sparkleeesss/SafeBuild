import axios, { AxiosError, type AxiosRequestConfig } from 'axios'
import type { ApiEnvelope } from '@/api/types'
import { readAccessToken } from '@/utils/session'

export class ApiError extends Error {
  readonly status: number
  readonly code: number | string
  readonly requestId?: string
  readonly isNetworkError: boolean

  constructor(
    message: string,
    options: { status?: number; code?: number | string; requestId?: string; isNetworkError?: boolean } = {},
  ) {
    super(message)
    this.name = 'ApiError'
    this.status = options.status ?? 0
    this.code = options.code ?? options.status ?? 0
    this.requestId = options.requestId
    this.isNetworkError = options.isNetworkError ?? false
  }
}

let unauthorizedHandler: (() => void) | null = null

export function setUnauthorizedHandler(handler: () => void): void {
  unauthorizedHandler = handler
}

const http = axios.create({
  baseURL: '/api/v1',
  timeout: 15000,
  headers: {
    'Content-Type': 'application/json',
  },
})

http.interceptors.request.use((config) => {
  const token = readAccessToken()
  if (token) {
    config.headers = config.headers ?? {}
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

function statusMessage(status: number): string {
  switch (status) {
    case 400:
      return '请求参数有误'
    case 401:
      return '登录状态已失效，请重新登录'
    case 403:
      return '当前账号没有执行该操作的权限'
    case 404:
      return '请求的资源不存在'
    case 409:
      return '当前状态冲突，请刷新后重试'
    case 422:
      return '提交的数据无法通过校验'
    case 500:
      return '服务器内部错误，请稍后重试'
    case 502:
    case 503:
    case 504:
      return '服务暂时不可用，请稍后重试'
    default:
      return `请求失败（HTTP ${status}）`
  }
}

function normalizeAxiosError(error: AxiosError): ApiError {
  const status = error.response?.status ?? 0
  const responseData = error.response?.data as Partial<ApiEnvelope<unknown>> | undefined
  const url = error.config?.url ?? ''

  if (status > 0) {
    const isLogin = url.includes('/auth/login')
    const serverMessage =
      responseData && typeof responseData === 'object' && typeof responseData.message === 'string'
        ? responseData.message.trim()
        : ''
    const message =
      serverMessage || (isLogin && status === 401 ? '用户名或密码错误' : statusMessage(status))
    const code = responseData && typeof responseData === 'object' && responseData.code !== undefined ? responseData.code : status
    const requestId =
      responseData && typeof responseData === 'object' && typeof responseData.requestId === 'string'
        ? responseData.requestId
        : undefined
    return new ApiError(message, { status, code, requestId })
  }

  if (error.code === 'ECONNABORTED' || error.code === 'ETIMEDOUT') {
    return new ApiError('请求超时，请检查网络或稍后重试', { isNetworkError: true })
  }

  // 请求被主动取消时保留标准取消语义，不提示网络错误
  if (axios.isCancel(error)) {
    return new ApiError('请求已取消', { isNetworkError: true })
  }

  return new ApiError('无法连接服务器，请检查网络或确认后端服务已启动', { isNetworkError: true })
}

http.interceptors.response.use(
  (response) => response,
  (error: unknown) => {
    if (axios.isAxiosError(error)) {
      const apiError = normalizeAxiosError(error)
      const url = error.config?.url ?? ''
      if (apiError.status === 401 && !url.includes('/auth/login')) {
        unauthorizedHandler?.()
      }
      return Promise.reject(apiError)
    }
    if (error instanceof ApiError) {
      return Promise.reject(error)
    }
    return Promise.reject(new ApiError('发生未知错误，请稍后重试'))
  },
)

export async function request<T>(config: AxiosRequestConfig): Promise<T> {
  try {
    const response = await http.request<ApiEnvelope<T>>(config)
    const envelope = response.data
    if (!envelope || typeof envelope !== 'object' || typeof envelope.code !== 'number') {
      throw new ApiError('服务端响应格式异常', { status: response.status })
    }
    if (envelope.code !== 0) {
      if (envelope.code === 401 && !(config.url ?? '').includes('/auth/login')) {
        unauthorizedHandler?.()
      }
      throw new ApiError(envelope.message || statusMessage(response.status), {
        status: response.status,
        code: envelope.code,
        requestId: envelope.requestId,
      })
    }
    return envelope.data
  } catch (error) {
    if (error instanceof ApiError) {
      throw error
    }
    if (axios.isAxiosError(error)) {
      throw normalizeAxiosError(error)
    }
    throw new ApiError('发生未知错误，请稍后重试')
  }
}

export function compactParams(params: object): Record<string, string | number | boolean> {
  const result: Record<string, string | number | boolean> = {}
  for (const [key, value] of Object.entries(params)) {
    if (value === undefined || value === null || value === '') continue
    if (typeof value === 'string' || typeof value === 'number' || typeof value === 'boolean') {
      result[key] = value
    }
  }
  return result
}

export function getErrorMessage(error: unknown, fallback = '操作失败，请稍后重试'): string {
  if (error instanceof ApiError) return error.message
  if (error instanceof Error && error.message) return error.message
  return fallback
}
