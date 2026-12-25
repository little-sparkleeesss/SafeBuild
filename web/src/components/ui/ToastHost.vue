<script setup lang="ts">
import { AlertCircle, AlertTriangle, CheckCircle2, Info, X } from 'lucide-vue-next'
import { useToast } from '@/composables/useToast'

const { toasts, dismissToast } = useToast()
</script>

<template>
  <Teleport to="body">
    <div class="toast-region" aria-live="polite" aria-atomic="false">
      <TransitionGroup name="toast" tag="div" class="toast-stack">
        <div
          v-for="item in toasts"
          :key="item.id"
          class="toast-item"
          :class="`toast-item--${item.tone}`"
          :role="item.tone === 'error' ? 'alert' : 'status'"
        >
          <span class="toast-icon" aria-hidden="true">
            <CheckCircle2 v-if="item.tone === 'success'" :size="18" />
            <AlertCircle v-else-if="item.tone === 'error'" :size="18" />
            <AlertTriangle v-else-if="item.tone === 'warning'" :size="18" />
            <Info v-else :size="18" />
          </span>
          <div class="toast-copy">
            <p v-if="item.title" class="toast-title">{{ item.title }}</p>
            <p class="toast-message">{{ item.message }}</p>
          </div>
          <button type="button" class="toast-close" aria-label="关闭提示" @click="dismissToast(item.id)">
            <X :size="15" aria-hidden="true" />
          </button>
        </div>
      </TransitionGroup>
    </div>
  </Teleport>
</template>

<style scoped>
.toast-region {
  position: fixed;
  right: 22px;
  bottom: 22px;
  z-index: var(--z-toast);
  width: min(380px, calc(100vw - 28px));
  pointer-events: none;
}

.toast-stack {
  display: flex;
  flex-direction: column;
  gap: 9px;
}

.toast-item {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 12px 12px 12px 13px;
  border: 1px solid var(--border-default);
  border-left-width: 3px;
  border-radius: var(--radius-md);
  background: #102237;
  box-shadow: var(--shadow-pop);
  pointer-events: auto;
}

.toast-item--success {
  border-left-color: var(--green);
}

.toast-item--error {
  border-left-color: var(--red);
}

.toast-item--warning {
  border-left-color: var(--amber);
}

.toast-item--info {
  border-left-color: var(--blue);
}

.toast-icon {
  flex: none;
  margin-top: 1px;
}

.toast-item--success .toast-icon {
  color: var(--green-text);
}

.toast-item--error .toast-icon {
  color: var(--red-text);
}

.toast-item--warning .toast-icon {
  color: var(--amber-text);
}

.toast-item--info .toast-icon {
  color: var(--blue-text);
}

.toast-copy {
  flex: 1;
  min-width: 0;
}

.toast-title {
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 600;
  line-height: 1.4;
}

.toast-message {
  color: var(--text-secondary);
  font-size: 12.5px;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.toast-title + .toast-message {
  margin-top: 2px;
}

.toast-close {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  flex: none;
  border: none;
  border-radius: 5px;
  background: transparent;
  color: var(--text-muted);
  transition:
    background-color var(--speed-fast) ease,
    color var(--speed-fast) ease;
}

.toast-close:hover {
  background: rgba(143, 173, 205, 0.12);
  color: var(--text-primary);
}

.toast-enter-active,
.toast-leave-active {
  transition:
    opacity 200ms ease,
    transform 240ms var(--ease-out);
}

.toast-enter-from,
.toast-leave-to {
  opacity: 0;
  transform: translateX(18px);
}

.toast-move {
  transition: transform 220ms var(--ease-out);
}

@media (max-width: 820px) {
  .toast-region {
    right: 14px;
    bottom: 82px;
  }
}
</style>
