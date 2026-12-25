<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { X } from 'lucide-vue-next'
import { trapTabKey } from '@/utils/focus'
import { lockBodyScroll, unlockBodyScroll } from '@/utils/scrollLock'

const props = withDefaults(
  defineProps<{
    open: boolean
    title: string
    subtitle?: string
    size?: 'sm' | 'md' | 'lg'
    closeOnOverlay?: boolean
    closeOnEsc?: boolean
    showClose?: boolean
  }>(),
  {
    subtitle: '',
    size: 'md',
    closeOnOverlay: true,
    closeOnEsc: true,
    showClose: true,
  },
)

const emit = defineEmits<{
  close: []
}>()

const panel = ref<HTMLElement | null>(null)
let locked = false

function lock() {
  if (!locked) {
    lockBodyScroll()
    locked = true
  }
}

function unlock() {
  if (locked) {
    unlockBodyScroll()
    locked = false
  }
}

function requestClose() {
  emit('close')
}

function onKeydown(event: KeyboardEvent) {
  if (!props.open) return
  if (event.key === 'Escape') {
    if (props.closeOnEsc) {
      event.preventDefault()
      requestClose()
    }
    return
  }
  if (event.key === 'Tab') {
    trapTabKey(event, panel.value)
  }
}

function onOverlayMousedown(event: MouseEvent) {
  if (event.target === event.currentTarget && props.closeOnOverlay) {
    requestClose()
  }
}

watch(
  () => props.open,
  async (isOpen) => {
    if (isOpen) {
      lock()
      window.addEventListener('keydown', onKeydown)
      await nextTick()
      panel.value?.focus()
    } else {
      window.removeEventListener('keydown', onKeydown)
      unlock()
    }
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  unlock()
})
</script>

<template>
  <Teleport to="body">
    <Transition name="modal">
      <div v-if="open" class="modal-overlay" @mousedown="onOverlayMousedown">
        <div
          ref="panel"
          class="modal-panel"
          :class="`modal-panel--${size}`"
          role="dialog"
          aria-modal="true"
          :aria-label="title"
          tabindex="-1"
        >
          <header class="modal-header">
            <div class="modal-heading">
              <h2 class="modal-title">{{ title }}</h2>
              <p v-if="subtitle" class="modal-subtitle">{{ subtitle }}</p>
            </div>
            <button
              v-if="showClose"
              type="button"
              class="icon-btn modal-close"
              aria-label="关闭弹窗"
              @click="requestClose"
            >
              <X :size="18" aria-hidden="true" />
            </button>
          </header>
          <div class="modal-body">
            <slot />
          </div>
          <footer v-if="$slots.footer" class="modal-footer">
            <slot name="footer" />
          </footer>
        </div>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.modal-overlay {
  position: fixed;
  inset: 0;
  z-index: var(--z-overlay);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  background: var(--bg-overlay);
  backdrop-filter: blur(5px);
}

.modal-panel {
  display: flex;
  flex-direction: column;
  width: min(100%, 540px);
  max-height: calc(100dvh - 48px);
  background: var(--bg-surface);
  border: 1px solid var(--border-default);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-pop), inset 0 1px 0 rgba(255, 255, 255, 0.05);
  outline: none;
  overflow: hidden;
}

.modal-panel--sm {
  width: min(100%, 430px);
}

.modal-panel--lg {
  width: min(100%, 720px);
}

.modal-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding: 20px 22px 14px;
  border-bottom: 1px solid var(--border-subtle);
}

.modal-heading {
  min-width: 0;
}

.modal-title {
  color: var(--text-primary);
  font-size: 17px;
  font-weight: 650;
  line-height: 1.35;
  letter-spacing: -0.01em;
}

.modal-subtitle {
  margin-top: 4px;
  color: var(--text-muted);
  font-size: 12.5px;
  line-height: 1.5;
}

.modal-close {
  flex: none;
  margin: -4px -6px 0 0;
}

.modal-body {
  padding: 18px 22px 20px;
  overflow-y: auto;
}

.modal-footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  padding: 14px 22px;
  border-top: 1px solid var(--border-subtle);
  background: rgba(7, 16, 28, 0.45);
}

.modal-enter-active,
.modal-leave-active {
  transition: opacity 180ms ease;
}

.modal-enter-active .modal-panel,
.modal-leave-active .modal-panel {
  transition:
    transform 240ms var(--ease-out),
    opacity 180ms ease;
}

.modal-enter-from,
.modal-leave-to {
  opacity: 0;
}

.modal-enter-from .modal-panel,
.modal-leave-to .modal-panel {
  opacity: 0;
  transform: translateY(10px) scale(0.975);
}

@media (max-width: 560px) {
  .modal-overlay {
    padding: 12px;
    align-items: flex-end;
  }

  .modal-panel {
    width: 100%;
    max-height: calc(100dvh - 24px);
  }

  .modal-header,
  .modal-body,
  .modal-footer {
    padding-left: 16px;
    padding-right: 16px;
  }
}
</style>
