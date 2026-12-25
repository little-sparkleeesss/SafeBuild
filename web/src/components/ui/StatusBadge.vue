<script setup lang="ts">
import type { Component } from 'vue'

withDefaults(
  defineProps<{
    tone?: string
    dot?: boolean
    pulse?: boolean
    icon?: Component
  }>(),
  {
    tone: 'neutral',
    dot: false,
    pulse: false,
    icon: undefined,
  },
)
</script>

<template>
  <span class="badge" :class="`badge--${tone}`">
    <span v-if="dot" class="badge-dot" :class="{ 'pulse-dot': pulse }" aria-hidden="true" />
    <component :is="icon" v-if="icon" :size="13" :stroke-width="2" aria-hidden="true" />
    <slot />
  </span>
</template>
