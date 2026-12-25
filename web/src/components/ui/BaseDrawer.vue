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
    width?: number
    closeOnOverlay?: boolean
    closeOnEsc?: boolean
  }>(),
  {
    subtitle: '',
    width: 580,
    closeOnOverlay: true,
    closeOnEsc: true,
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
    <Transition name="drawer">
      <div v-if="open" class="drawer-overlay" @mousedown="onOverlayMousedown">
        <aside
          ref="panel"
          class="drawer-panel"
          :style="{ width: `min(100vw, ${width}px)` }"
          role="dialog"
          aria-modal="true"
          :aria-label="title"
          tabindex="-1"
        >
          <header class="drawer-header">
            <div class="drawer-heading">
              <slot name="header">
                <h2 class="drawer-title">{{ title }}</h2>
                <p v-if="subtitle" class="drawer-subtitle">{{ subtitle }}</p>
              </slot>
            </div>
            <button type="button" class="icon-btn drawer-close" aria-label="关闭侧边面板" @click="requestClose">
              <X :size="19" aria-hidden="true" />
            </button>
          </header>
          <div class="drawer-body">
            <slot />
          </div>
          <footer v-if="$slots.footer" class="drawer-footer">
            <slot name="footer" />
          </footer>
        </aside>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.drawer-overlay {
  position: fixed;
  inset: 0;
  z-index: var(--z-overlay);
  display: flex;
  justify-content: flex-end;
  background: var(--bg-overlay);
  backdrop-filter: blur(4px);
}

.drawer-panel {
  display: flex;
  flex-direction: column;
  height: 100dvh;
  max-width: 100vw;
  background: var(--bg-surface);
  border-left: 1px solid var(--border-default);
  box-shadow: var(--shadow-pop), inset 1px 0 0 rgba(255, 255, 255, 0.04);
  outline: none;
}

.drawer-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
  flex: none;
  padding: 20px 22px 16px;
  border-bottom: 1px solid var(--border-subtle);
  background: linear-gradient(180deg, rgba(19, 39, 62, 0.65), rgba(14, 28, 46, 0));
}

.drawer-heading {
  min-width: 0;
  flex: 1;
}

.drawer-title {
  color: var(--text-primary);
  font-size: 17px;
  font-weight: 650;
  line-height: 1.35;
  letter-spacing: -0.01em;
}

.drawer-subtitle {
  margin-top: 4px;
  color: var(--text-muted);
  font-size: 12.5px;
}

.drawer-close {
  flex: none;
  margin: -4px -6px 0 0;
}

.drawer-body {
  flex: 1;
  min-height: 0;
  padding: 18px 22px 24px;
  overflow-y: auto;
  overscroll-behavior: contain;
}

.drawer-footer {
  flex: none;
  padding: 14px 22px;
  border-top: 1px solid var(--border-subtle);
  background: rgba(7, 16, 28, 0.55);
}

.drawer-enter-active,
.drawer-leave-active {
  transition: opacity 200ms ease;
}

.drawer-enter-active .drawer-panel,
.drawer-leave-active .drawer-panel {
  transition: transform 280ms var(--ease-out);
}

.drawer-enter-from,
.drawer-leave-to {
  opacity: 0;
}

.drawer-enter-from .drawer-panel,
.drawer-leave-to .drawer-panel {
  transform: translateX(100%);
}

@media (max-width: 600px) {
  .drawer-header {
    padding: 16px 16px 13px;
  }

  .drawer-body {
    padding: 16px 16px 22px;
  }

  .drawer-footer {
    padding: 12px 16px;
  }
}
</style>
