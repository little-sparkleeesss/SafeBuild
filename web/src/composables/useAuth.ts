import { computed, reactive } from 'vue'
import { fetchCurrentUser, login as loginApi } from '@/api/auth'
import type { LoginResponse, User } from '@/api/types'
import { clearStoredSession, readStoredSession, saveStoredSession } from '@/utils/session'

export interface AuthState {
  token: string | null
  user: User | null
  expiresAt: number | null
}

const DEFAULT_SESSION_MS = 8 * 3600_000

function normalizeExpiresAt(value: unknown): number {
  const num = Number(value)
  if (!Number.isFinite(num) || num <= 0) return Date.now() + DEFAULT_SESSION_MS
  // 需求约定为 UTC 毫秒；若后端误传秒级时间戳则做一次兼容
  return num < 1e12 ? num * 1000 : num
}

const stored = readStoredSession()
const initialState: AuthState =
  stored && stored.expiresAt > Date.now()
    ? { token: stored.token, user: stored.user, expiresAt: stored.expiresAt }
    : { token: null, user: null, expiresAt: null }

if (stored && stored.expiresAt <= Date.now()) {
  clearStoredSession()
}

const state = reactive<AuthState>(initialState)

export const authState = state

export const currentUser = computed(() => state.user)
export const isAdmin = computed(() => state.user?.role === 'ADMIN')

export function hasValidSession(): boolean {
  if (!state.token || !state.user) return false
  if (state.expiresAt && state.expiresAt <= Date.now()) {
    clearAuth()
    return false
  }
  return true
}

export async function loginWithPassword(username: string, password: string): Promise<LoginResponse> {
  const result = await loginApi({ username, password })
  const expiresAt = normalizeExpiresAt(result.expiresAt)
  state.token = result.token
  state.user = result.user
  state.expiresAt = expiresAt
  saveStoredSession({ token: result.token, user: result.user, expiresAt })
  return { ...result, expiresAt }
}

export async function refreshCurrentUser(): Promise<User> {
  const user = await fetchCurrentUser()
  if (state.token) {
    state.user = user
    saveStoredSession({
      token: state.token,
      user,
      expiresAt: state.expiresAt ?? Date.now() + DEFAULT_SESSION_MS,
    })
  }
  return user
}

export function clearAuth(): void {
  clearStoredSession()
  state.token = null
  state.user = null
  state.expiresAt = null
}

export function useAuth() {
  return {
    state,
    currentUser,
    isAdmin,
    hasValidSession,
    loginWithPassword,
    refreshCurrentUser,
    clearAuth,
  }
}
