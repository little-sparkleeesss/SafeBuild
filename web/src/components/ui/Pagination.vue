<script setup lang="ts">
import { computed } from 'vue'
import { ChevronLeft, ChevronRight } from 'lucide-vue-next'

const props = withDefaults(
  defineProps<{
    page: number
    size: number
    total: number
  }>(),
  {},
)

const emit = defineEmits<{
  'update:page': [page: number]
}>()

const totalPages = computed(() => Math.max(1, Math.ceil(props.total / Math.max(1, props.size))))

const pages = computed<(number | 'gap')[]>(() => {
  const count = totalPages.value
  const current = Math.min(Math.max(1, props.page), count)
  if (count <= 7) return Array.from({ length: count }, (_, i) => i + 1)
  if (current <= 3) return [1, 2, 3, 4, 'gap', count]
  if (current >= count - 2) return [1, 'gap', count - 3, count - 2, count - 1, count]
  return [1, 'gap', current - 1, current, current + 1, 'gap', count]
})

function go(target: number) {
  const next = Math.min(Math.max(1, target), totalPages.value)
  if (next !== props.page) emit('update:page', next)
}
</script>

<template>
  <div v-if="total > 0" class="pagination">
    <span class="pagination-info">
      共 <span class="num">{{ total }}</span> 条 · 第 <span class="num">{{ page }}</span> / {{ totalPages }} 页
    </span>
    <nav class="pagination-controls" aria-label="分页">
      <button
        type="button"
        class="page-btn"
        :disabled="page <= 1"
        aria-label="上一页"
        @click="go(page - 1)"
      >
        <ChevronLeft :size="15" aria-hidden="true" />
      </button>
      <template v-for="(item, idx) in pages" :key="item === 'gap' ? `gap-${idx}` : item">
        <span v-if="item === 'gap'" class="page-gap" aria-hidden="true">…</span>
        <button
          v-else
          type="button"
          class="page-btn"
          :class="{ 'is-active': item === page }"
          :aria-current="item === page ? 'page' : undefined"
          :aria-label="`第 ${item} 页`"
          @click="go(item)"
        >
          {{ item }}
        </button>
      </template>
      <button
        type="button"
        class="page-btn"
        :disabled="page >= totalPages"
        aria-label="下一页"
        @click="go(page + 1)"
      >
        <ChevronRight :size="15" aria-hidden="true" />
      </button>
    </nav>
  </div>
</template>

<style scoped>
.page-gap {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 20px;
  color: var(--text-muted);
  font-size: 12px;
}
</style>
