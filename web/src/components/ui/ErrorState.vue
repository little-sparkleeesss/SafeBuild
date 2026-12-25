<script setup lang="ts">
import { AlertTriangle, RefreshCw } from 'lucide-vue-next'

withDefaults(
  defineProps<{
    title?: string
    message: string
    retryLabel?: string
    compact?: boolean
  }>(),
  {
    title: '数据加载失败',
    retryLabel: '重新加载',
    compact: false,
  },
)

defineEmits<{
  retry: []
}>()
</script>

<template>
  <div class="error-state" :class="{ 'error-state--compact': compact }" role="alert">
    <div class="error-icon" aria-hidden="true">
      <AlertTriangle :size="compact ? 18 : 22" :stroke-width="1.8" />
    </div>
    <div class="error-copy">
      <p class="error-title">{{ title }}</p>
      <p class="error-message">{{ message }}</p>
    </div>
    <button type="button" class="btn btn--secondary btn--sm" @click="$emit('retry')">
      <RefreshCw :size="14" aria-hidden="true" />
      {{ retryLabel }}
    </button>
  </div>
</template>

<style scoped>
.error-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 32px 20px;
  text-align: center;
}

.error-state--compact {
  flex-direction: row;
  text-align: left;
  padding: 16px;
  flex-wrap: wrap;
}

.error-icon {
  display: grid;
  place-items: center;
  width: 42px;
  height: 42px;
  border-radius: 12px;
  background: var(--red-soft);
  border: 1px solid var(--red-border);
  color: var(--red-text);
  flex: none;
}

.error-state--compact .error-icon {
  width: 34px;
  height: 34px;
  border-radius: 9px;
}

.error-copy {
  min-width: 0;
}

.error-title {
  color: var(--text-primary);
  font-size: 14px;
  font-weight: 600;
}

.error-message {
  margin-top: 3px;
  color: var(--text-muted);
  font-size: 12.5px;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.error-state--compact .error-copy {
  flex: 1;
}
</style>
