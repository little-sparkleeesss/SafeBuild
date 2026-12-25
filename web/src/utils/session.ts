import type { User } from '@/api/types'

const TOKEN_KEY = 'bsm.accessToken'
const USER_KEY = 'bsm.user'
const EXPIRES_KEY = 'bsm.expiresAt'

export interface StoredSession {
  token: string
  user: User
  expiresAt: number
}

function safeGet(key: string): string | null {
  try {
    return window.localStorage.getItem(key)
  } catch {
    return null
  }
}

export function readStoredSession(): StoredSession | null {
  const token = safeGet(TOKEN_KEY)
  const rawUser = safeGet(USER_KEY)
  const rawExpires = safeGet(EXPIRES_KEY)
  if (!token || !rawUser) return null

  try {
    const user = JSON.parse(rawUser) as User
    if (!user || typeof user.id !== 'string' || typeof user.username !== 'string') {
      return null
    }
    if (user.role !== 'ADMIN' && user.role !== 'SAFETY_OPERATOR') {
      return null
    }
    const parsedExpires = rawExpires ? Number(rawExpires) : NaN
    const expiresAt =
      Number.isFinite(parsedExpires) && parsedExpires > 0 ? parsedExpires : Date.now() + 8 * 3600_000
    return { token, user, expiresAt }
  } catch {
    return null
  }
}

export function saveStoredSession(session: StoredSession): void {
  try {
    window.localStorage.setItem(TOKEN_KEY, session.token)
    window.localStorage.setItem(USER_KEY, JSON.stringify(session.user))
    window.localStorage.setItem(EXPIRES_KEY, String(session.expiresAt))
  } catch {
    // 存储不可用时仍允许当前会话在内存中工作
  }
}

export function clearStoredSession(): void {
  try {
    window.localStorage.removeItem(TOKEN_KEY)
    window.localStorage.removeItem(USER_KEY)
    window.localStorage.removeItem(EXPIRES_KEY)
  } catch {
    // ignore
  }
}

export function readAccessToken(): string | null {
  return safeGet(TOKEN_KEY)
}
