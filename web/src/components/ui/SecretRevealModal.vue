<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { Check, Copy, KeyRound, ShieldAlert } from 'lucide-vue-next'
import BaseModal from '@/components/ui/BaseModal.vue'
import { copyToClipboard } from '@/utils/clipboard'
import { deviceTypeLabel, shortId } from '@/utils/format'
import { toast } from '@/composables/useToast'

const props = withDefaults(
  defineProps<{
    open: boolean
    value: string
    kind: 'secret' | 'streamKey'
    deviceName?: string
    deviceId?: string
    deviceType?: string
  }>(),
  {
    deviceName: '',
    deviceId: '',
    deviceType: '',
  },
)

const emit = defineEmits<{
  close: []
}>()

const copied = ref(false)
let resetTimer: ReturnType<typeof setTimeout> | null = null

const isStreamKey = computed(() => props.kind === 'streamKey')
const modalTitle = computed(() => (isStreamKey.value ? '推流密钥已生成' : '设备凭据已生成'))
const fieldLabel = computed(() => (isStreamKey.value ? '推流密钥 streamKey' : '设备密钥 secret'))
const warningText = computed(() =>
  isStreamKey.value
    ? '此推流密钥仅显示一次，关闭后将无法再次查看。请立即复制并妥善保存；重置后旧密钥立即失效，正在进行的推流会被断开。'
    : '此设备密钥仅显示一次，关闭后将无法再次查看。请立即复制并妥善保存；重置后旧密钥立即失效，现有设备连接会被断开。',
)

function clearTimer() {
  if (resetTimer) {
    clearTimeout(resetTimer)
    resetTimer = null
  }
}

watch(
  () => [props.open, props.value] as const,
  () => {
    clearTimer()
    copied.value = false
  },
)

onBeforeUnmount(clearTimer)

async function handleCopy() {
  const ok = await copyToClipboard(props.value)
  if (ok) {
    copied.value = true
    toast.success(isStreamKey.value ? '推流密钥已复制到剪贴板' : '设备密钥已复制到剪贴板')
    clearTimer()
    resetTimer = setTimeout(() => {
      copied.value = false
      resetTimer = null
    }, 2200)
  } else {
    toast.error('自动复制失败，请手动选中密钥文本后复制')
  }
}
</script>

<template>
  <BaseModal :open="open" :title="modalTitle" size="md" :close-on-overlay="false" @close="emit('close')">
    <div class="secret-body">
      <div class="inline-alert inline-alert--warning secret-warning" role="alert">
        <ShieldAlert :size="17" aria-hidden="true" />
        <span>{{ warningText }}</span>
      </div>

      <dl v-if="deviceName || deviceId" class="secret-device">
        <div v-if="deviceName">
          <dt>设备名称</dt>
          <dd>{{ deviceName }}</dd>
        </div>
        <div v-if="deviceType">
          <dt>设备类型</dt>
          <dd>{{ deviceTypeLabel(deviceType) }}</dd>
        </div>
        <div v-if="deviceId">
          <dt>设备 ID</dt>
          <dd class="mono">{{ deviceId }}</dd>
        </div>
      </dl>

      <div class="secret-field">
        <span class="field-label">
          <KeyRound :size="14" aria-hidden="true" />
          {{ fieldLabel }}
        </span>
        <div class="secret-value-row">
          <code class="secret-value" data-testid="one-time-secret">{{ value }}</code>
          <button type="button" class="btn btn--primary secret-copy" @click="handleCopy">
            <Check v-if="copied" :size="15" aria-hidden="true" />
            <Copy v-else :size="15" aria-hidden="true" />
            {{ copied ? '已复制' : '复制' }}
          </button>
        </div>
      </div>

      <p v-if="deviceId" class="secret-hint">
        设备 ID：<span class="mono">{{ shortId(deviceId, 12) }}</span>。请将凭据写入本地模拟器配置，不要提交到代码仓库或聊天记录。
      </p>
    </div>

    <template #footer>
      <button type="button" class="btn btn--secondary" @click="emit('close')">我已保存，关闭</button>
    </template>
  </BaseModal>
</template>

<style scoped>
.secret-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.secret-warning {
  line-height: 1.6;
}

.secret-device {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 16px;
  padding: 12px 14px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: rgba(7, 16, 28, 0.45);
}

.secret-device > div:last-child:nth-child(odd) {
  grid-column: 1 / -1;
}

.secret-device dt {
  color: var(--text-muted);
  font-size: 11.5px;
}

.secret-device dd {
  margin-top: 2px;
  color: var(--text-primary);
  font-size: 13px;
  overflow-wrap: anywhere;
}

.secret-field {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.secret-value-row {
  display: flex;
  align-items: stretch;
  gap: 8px;
}

.secret-value {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  padding: 10px 12px;
  border: 1px dashed var(--amber-border);
  border-radius: var(--radius-sm);
  background: rgba(246, 167, 35, 0.06);
  color: var(--amber-text);
  font-family: var(--font-mono);
  font-size: 13px;
  line-height: 1.5;
  overflow-wrap: anywhere;
  user-select: all;
}

.secret-copy {
  flex: none;
  min-width: 88px;
}

.secret-hint {
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.6;
}

@media (max-width: 520px) {
  .secret-value-row {
    flex-direction: column;
  }

  .secret-copy {
    width: 100%;
  }
}
</style>
