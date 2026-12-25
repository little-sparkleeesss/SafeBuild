import { ref } from 'vue'

export type ToastTone = 'success' | 'error' | 'info' | 'warning'

export interface ToastItem {
  id: number
  tone: ToastTone
  message: string
  title?: string
}

export interface ToastOptions {
  tone?: ToastTone
  title?: string
  duration?: number
}

const MAX_TOASTS = 4
const DEFAULT_DURATION = 4500

const toasts = ref<ToastItem[]>([])
const timers = new Map<number, ReturnType<typeof setTimeout>>()
let nextId = 1

export function dismissToast(id: number): void {
  const timer = timers.get(id)
  if (timer) {
    clearTimeout(timer)
    timers.delete(id)
  }
  toasts.value = toasts.value.filter((item) => item.id !== id)
}

export function pushToast(message: string, options: ToastOptions = {}): number {
  const id = nextId++
  const item: ToastItem = {
    id,
    tone: options.tone ?? 'info',
    message,
    title: options.title,
  }

  toasts.value = [...toasts.value, item]
  if (toasts.value.length > MAX_TOASTS) {
    const oldest = toasts.value[0]
    if (oldest) dismissToast(oldest.id)
  }

  const duration = options.duration ?? DEFAULT_DURATION
  if (duration > 0) {
    const timer = setTimeout(() => {
      timers.delete(id)
      toasts.value = toasts.value.filter((entry) => entry.id !== id)
    }, duration)
    timers.set(id, timer)
  }
  return id
}

export const toast = {
  success(message: string, title?: string) {
    return pushToast(message, { tone: 'success', title })
  },
  error(message: string, title?: string) {
    return pushToast(message, { tone: 'error', title, duration: 6000 })
  },
  info(message: string, title?: string) {
    return pushToast(message, { tone: 'info', title })
  },
  warning(message: string, title?: string) {
    return pushToast(message, { tone: 'warning', title, duration: 5500 })
  },
}

export function useToast() {
  return {
    toasts,
    toast,
    pushToast,
    dismissToast,
  }
}
