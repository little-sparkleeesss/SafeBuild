import { request } from '@/api/http'
import type { LoginResponse, User } from '@/api/types'

export function login(payload: { username: string; password: string }): Promise<LoginResponse> {
  return request<LoginResponse>({ method: 'POST', url: '/auth/login', data: payload })
}

export function fetchCurrentUser(): Promise<User> {
  return request<User>({ method: 'GET', url: '/auth/me' })
}
