<script setup lang="ts">
import { Info, LoaderCircle, TriangleAlert } from 'lucide-vue-next'
import BaseModal from '@/components/ui/BaseModal.vue'

const props = withDefaults(
  defineProps<{
    open: boolean
    title: string
    message: string
    detail?: string
    confirmText?: string
    cancelText?: string
    tone?: 'danger' | 'primary'
    loading?: boolean
  }>(),
  {
    detail: '',
    confirmText: '确认',
    cancelText: '取消',
    tone: 'danger',
    loading: false,
  },
)

const emit = defineEmits<{
  confirm: []
  cancel: []
}>()

function handleClose() {
  if (props.loading) return
  emit('cancel')
}
</script>

<template>
  <BaseModal
    :open="open"
    :title="title"
    size="sm"
    :close-on-overlay="!loading"
    :close-on-esc="!loading"
    :show-close="!loading"
    @close="handleClose"
  >
    <div class="confirm-body">
      <div class="confirm-icon" :class="`confirm-icon--${tone}`" aria-hidden="true">
        <TriangleAlert v-if="tone === 'danger'" :size="20" />
        <Info v-else :size="20" />
      </div>
      <div class="confirm-copy">
        <p class="confirm-message">{{ message }}</p>
        <p v-if="detail" class="confirm-detail">{{ detail }}</p>
      </div>
    </div>
    <template #footer>
      <button type="button" class="btn btn--secondary" :disabled="loading" @click="emit('cancel')">
        {{ cancelText }}
      </button>
      <button
        type="button"
        class="btn"
        :class="tone === 'danger' ? 'btn--danger' : 'btn--primary'"
        :disabled="loading"
        @click="emit('confirm')"
      >
        <LoaderCircle v-if="loading" :size="15" class="spin" aria-hidden="true" />
        {{ confirmText }}
      </button>
    </template>
  </BaseModal>
</template>

<style scoped>
.confirm-body {
  display: flex;
  align-items: flex-start;
  gap: 14px;
}

.confirm-icon {
  display: grid;
  place-items: center;
  width: 40px;
  height: 40px;
  border-radius: 10px;
  flex: none;
}

.confirm-icon--danger {
  background: var(--red-soft);
  border: 1px solid var(--red-border);
  color: var(--red-text);
}

.confirm-icon--primary {
  background: var(--amber-soft);
  border: 1px solid var(--amber-border);
  color: var(--amber-text);
}

.confirm-copy {
  min-width: 0;
  padding-top: 1px;
}

.confirm-message {
  color: var(--text-primary);
  font-size: 14px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}

.confirm-detail {
  margin-top: 8px;
  color: var(--text-muted);
  font-size: 12.5px;
  line-height: 1.6;
}
</style>
