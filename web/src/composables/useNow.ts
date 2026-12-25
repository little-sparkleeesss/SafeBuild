import { onMounted, onUnmounted, ref, type Ref } from 'vue'

/**
 * 返回按固定间隔刷新的当前时间戳，用于倒计时、相对时间等展示。
 */
export function useNow(intervalMs = 1000): Ref<number> {
  const now = ref(Date.now())
  let timer: ReturnType<typeof setInterval> | null = null

  onMounted(() => {
    now.value = Date.now()
    timer = setInterval(() => {
      now.value = Date.now()
    }, intervalMs)
  })

  onUnmounted(() => {
    if (timer) {
      clearInterval(timer)
      timer = null
    }
  })

  return now
}
