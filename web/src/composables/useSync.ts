import { onMounted, onUnmounted, ref, watch } from 'vue'
import { onMonitorResync } from '@/composables/useMonitorSocket'

const manualResyncTick = ref(0)

export function requestResync(): void {
  manualResyncTick.value += 1
}

/**
 * 注册快照重同步回调：WebSocket 断线重连成功后，或用户点击顶栏“同步”时触发。
 * 视图在回调中重新拉取 REST 快照，保证增量事件丢失后状态仍一致。
 */
export function useResync(callback: () => void | Promise<void>): void {
  let unsubscribe: (() => void) | null = null

  const run = () => {
    try {
      const result = callback()
      if (result && typeof (result as Promise<void>).catch === 'function') {
        ;(result as Promise<void>).catch((error) => {
          console.error('[resync] 同步失败', error)
        })
      }
    } catch (error) {
      console.error('[resync] 同步失败', error)
    }
  }

  onMounted(() => {
    unsubscribe = onMonitorResync(run)
  })

  onUnmounted(() => {
    unsubscribe?.()
    unsubscribe = null
  })

  watch(manualResyncTick, run)
}
