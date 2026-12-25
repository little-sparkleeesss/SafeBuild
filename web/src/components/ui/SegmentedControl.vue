<script setup lang="ts" generic="T extends string">
withDefaults(
  defineProps<{
    modelValue: T
    options: Array<{ value: T; label: string; title?: string }>
    size?: 'sm' | 'md'
    ariaLabel?: string
  }>(),
  {
    size: 'md',
    ariaLabel: '选项',
  },
)

const emit = defineEmits<{
  'update:modelValue': [value: T]
}>()
</script>

<template>
  <div class="segmented" :class="`segmented--${size}`" role="radiogroup" :aria-label="ariaLabel">
    <button
      v-for="option in options"
      :key="option.value"
      type="button"
      role="radio"
      :aria-checked="option.value === modelValue"
      :title="option.title"
      class="segmented-item"
      :class="{ 'is-active': option.value === modelValue }"
      @click="emit('update:modelValue', option.value)"
    >
      {{ option.label }}
    </button>
  </div>
</template>

<style scoped>
.segmented {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 2px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: rgba(6, 13, 23, 0.5);
}

.segmented-item {
  min-height: 28px;
  padding: 0 10px;
  border: 1px solid transparent;
  border-radius: 5px;
  background: transparent;
  color: var(--text-muted);
  font-size: 12.5px;
  font-weight: 550;
  white-space: nowrap;
  transition:
    background-color var(--speed-fast) ease,
    color var(--speed-fast) ease,
    border-color var(--speed-fast) ease;
}

.segmented--sm .segmented-item {
  min-height: 25px;
  padding: 0 8px;
  font-size: 12px;
}

.segmented-item:hover {
  color: var(--text-primary);
}

.segmented-item.is-active {
  background: var(--bg-surface-raised);
  border-color: var(--border-default);
  color: var(--amber-text);
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.25);
}
</style>
