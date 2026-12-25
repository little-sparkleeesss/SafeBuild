<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import {
  Activity,
  AlertCircle,
  Cctv,
  Droplets,
  LoaderCircle,
  MapPin,
} from 'lucide-vue-next'
import { createDevice, updateDevice } from '@/api'
import type {
  Device,
  DeviceCreateInput,
  DeviceCredentialsResult,
  DeviceType,
  MonitoringPoint,
} from '@/api/types'
import { getErrorMessage } from '@/api/http'
import BaseModal from '@/components/ui/BaseModal.vue'

const props = withDefaults(
  defineProps<{
    open: boolean
    mode: 'create' | 'edit'
    device?: Device | null
    points: MonitoringPoint[]
  }>(),
  {
    device: null,
  },
)

const emit = defineEmits<{
  close: []
  saved: [payload: { mode: 'create' | 'edit'; result: DeviceCredentialsResult }]
}>()

interface TypeOption {
  value: DeviceType
  label: string
  description: string
  icon: typeof Activity
}

const TYPE_OPTIONS: TypeOption[] = [
  {
    value: 'ENV_SENSOR',
    label: '环境传感器',
    description: '上报 PM10、噪声、温湿度与风速',
    icon: Activity,
  },
  {
    value: 'SPRINKLER',
    label: '喷淋器',
    description: '接收开停命令并回传执行状态',
    icon: Droplets,
  },
  {
    value: 'CAMERA',
    label: '摄像头',
    description: 'RTMP 推流，经平台提供 HLS 直播',
    icon: Cctv,
  },
]

const form = reactive<{
  name: string
  type: DeviceType
  pointId: string
  enabled: boolean
}>({
  name: '',
  type: 'ENV_SENSOR',
  pointId: '',
  enabled: true,
})

const errors = reactive({
  name: '',
  pointId: '',
})

const serverError = ref('')
const saving = ref(false)

function resetForm(): void {
  const current = props.device
  const isEdit = props.mode === 'edit' && current
  form.name = isEdit ? current.name : ''
  form.type = isEdit ? current.type : 'ENV_SENSOR'
  form.pointId = isEdit ? current.pointId : (props.points[0]?.id ?? '')
  form.enabled = isEdit ? current.enabled : true
  errors.name = ''
  errors.pointId = ''
  serverError.value = ''
}

watch(
  () => [props.open, props.mode, props.device?.id] as const,
  ([isOpen]) => {
    if (isOpen) resetForm()
  },
  { immediate: true },
)

watch(
  () => props.points,
  (list) => {
    if (props.open && props.mode === 'create' && !form.pointId && list.length > 0) {
      form.pointId = list[0]?.id ?? ''
    }
  },
)

function selectType(type: DeviceType): void {
  if (props.mode === 'edit') return
  form.type = type
}

function validate(): boolean {
  const name = form.name.trim()
  if (!name) {
    errors.name = '请输入设备名称'
  } else if (name.length > 100) {
    errors.name = '设备名称不能超过 100 个字符'
  } else {
    errors.name = ''
  }
  errors.pointId = form.pointId ? '' : '请选择所属监测点'
  return !errors.name && !errors.pointId
}

async function handleSubmit(): Promise<void> {
  if (saving.value || !validate()) return
  saving.value = true
  serverError.value = ''

  try {
    if (props.mode === 'create') {
      const payload: DeviceCreateInput = {
        name: form.name.trim(),
        type: form.type,
        pointId: form.pointId,
        enabled: form.enabled,
      }
      const result = await createDevice(payload)
      emit('saved', { mode: 'create', result })
    } else if (props.device) {
      const updated = await updateDevice(props.device.id, {
        name: form.name.trim(),
        pointId: form.pointId,
        enabled: form.enabled,
      })
      emit('saved', { mode: 'edit', result: { device: updated } })
    }
    emit('close')
  } catch (error) {
    serverError.value = getErrorMessage(
      error,
      props.mode === 'create' ? '创建设备失败，请稍后重试' : '保存设备失败，请稍后重试',
    )
  } finally {
    saving.value = false
  }
}

function handleClose(): void {
  if (saving.value) return
  emit('close')
}
</script>

<template>
  <BaseModal
    :open="open"
    :title="mode === 'create' ? '新增设备' : '编辑设备'"
    :subtitle="
      mode === 'create'
        ? '创建成功后系统会生成一次性接入凭据，关闭弹窗后无法再次查看。'
        : '修改设备名称、所属监测点或启用状态，保存后立即生效。'
    "
    :close-on-overlay="!saving"
    :close-on-esc="!saving"
    :show-close="!saving"
    @close="handleClose"
  >
    <form id="device-form" class="device-form" novalidate @submit.prevent="handleSubmit">
      <div class="field">
        <label class="field-label" for="device-name">
          设备名称 <span class="required" aria-hidden="true">*</span>
        </label>
        <input
          id="device-name"
          v-model="form.name"
          class="input"
          type="text"
          maxlength="100"
          placeholder="例如：1 号扬尘传感器、主入口喷淋"
          :aria-invalid="Boolean(errors.name)"
          :disabled="saving"
          autocomplete="off"
        />
        <span v-if="errors.name" class="field-error">{{ errors.name }}</span>
      </div>

      <div class="field">
        <span class="field-label">
          设备类型 <span v-if="mode === 'create'" class="required" aria-hidden="true">*</span>
        </span>

        <div v-if="mode === 'create'" class="type-options" role="radiogroup" aria-label="设备类型">
          <button
            v-for="option in TYPE_OPTIONS"
            :key="option.value"
            type="button"
            role="radio"
            :aria-checked="form.type === option.value"
            class="type-option"
            :class="{ 'is-selected': form.type === option.value }"
            :disabled="saving"
            @click="selectType(option.value)"
          >
            <span class="type-icon" aria-hidden="true">
              <component :is="option.icon" :size="17" />
            </span>
            <span class="type-copy">
              <span class="type-name">{{ option.label }}</span>
              <span class="type-desc">{{ option.description }}</span>
            </span>
          </button>
        </div>

        <div v-else class="edit-type-row">
          <span class="badge badge--neutral">
            <component
              :is="TYPE_OPTIONS.find((item) => item.value === form.type)?.icon ?? Activity"
              :size="13"
              aria-hidden="true"
            />
            {{ TYPE_OPTIONS.find((item) => item.value === form.type)?.label ?? form.type }}
          </span>
          <span class="field-hint">设备类型创建后不可修改。</span>
        </div>
      </div>

      <div class="field">
        <label class="field-label" for="device-point">
          所属监测点 <span class="required" aria-hidden="true">*</span>
        </label>
        <select
          id="device-point"
          v-model="form.pointId"
          class="select"
          :aria-invalid="Boolean(errors.pointId)"
          :disabled="saving || points.length === 0"
        >
          <option v-if="points.length === 0" value="">暂无可选监测点</option>
          <option
            v-if="form.pointId && !points.some((point) => point.id === form.pointId)"
            :value="form.pointId"
          >
            {{ device?.pointName || form.pointId }}
          </option>
          <option v-for="point in points" :key="point.id" :value="point.id">
            {{ point.name }}
          </option>
        </select>
        <span v-if="errors.pointId" class="field-error">{{ errors.pointId }}</span>
        <span v-else-if="points.length === 0" class="field-error">
          暂无可选监测点，请先在「监测点管理」中创建点位。
        </span>
        <span v-else class="field-hint">
          <MapPin :size="12" class="hint-icon" aria-hidden="true" />
          设备归属且仅归属一个监测点，点位坐标用于三维现场定位。
        </span>
      </div>

      <div class="enabled-row">
        <div class="enabled-copy">
          <p class="enabled-title">启用设备</p>
          <p class="enabled-hint">停用后立即断开连接并置为“已停用”；重新启用后需等待设备重新认证或推流。</p>
        </div>
        <button
          type="button"
          class="switch"
          :class="{ 'is-on': form.enabled }"
          role="switch"
          :aria-checked="form.enabled"
          aria-label="启用设备"
          :disabled="saving"
          @click="form.enabled = !form.enabled"
        />
      </div>

      <div v-if="serverError" class="inline-alert inline-alert--error" role="alert">
        <AlertCircle :size="16" aria-hidden="true" />
        <span>{{ serverError }}</span>
      </div>
    </form>

    <template #footer>
      <button type="button" class="btn btn--secondary" :disabled="saving" @click="handleClose">
        取消
      </button>
      <button
        type="submit"
        form="device-form"
        class="btn btn--primary"
        :disabled="saving || (mode === 'create' && points.length === 0)"
      >
        <LoaderCircle v-if="saving" :size="15" class="spin" aria-hidden="true" />
        {{ saving ? '正在保存…' : mode === 'create' ? '创建设备' : '保存修改' }}
      </button>
    </template>
  </BaseModal>
</template>

<style scoped>
.device-form {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.required {
  color: var(--amber);
}

.type-options {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}

.type-option {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 11px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: rgba(8, 19, 33, 0.45);
  text-align: left;
  transition:
    border-color var(--speed-fast) ease,
    background-color var(--speed-fast) ease;
}

.type-option:hover:not(:disabled) {
  border-color: var(--border-default);
  background: rgba(22, 43, 69, 0.55);
}

.type-option.is-selected {
  border-color: var(--amber-border);
  background: var(--amber-soft);
  box-shadow: 0 0 0 1px rgba(246, 167, 35, 0.16);
}

.type-option:disabled {
  opacity: 0.6;
}

.type-icon {
  display: grid;
  place-items: center;
  width: 29px;
  height: 29px;
  border: 1px solid var(--border-default);
  border-radius: 8px;
  background: rgba(143, 173, 205, 0.08);
  color: var(--text-secondary);
}

.type-option.is-selected .type-icon {
  border-color: var(--amber-border);
  color: var(--amber-text);
  background: rgba(246, 167, 35, 0.12);
}

.type-copy {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.type-name {
  color: var(--text-primary);
  font-size: 12.5px;
  font-weight: 600;
}

.type-desc {
  color: var(--text-muted);
  font-size: 10.5px;
  line-height: 1.4;
}

.edit-type-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  min-height: 38px;
}

.hint-icon {
  display: inline;
  vertical-align: -2px;
  margin-right: 3px;
}

.enabled-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 12px 13px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: rgba(8, 19, 33, 0.4);
}

.enabled-copy {
  min-width: 0;
}

.enabled-title {
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 600;
}

.enabled-hint {
  margin-top: 3px;
  color: var(--text-muted);
  font-size: 11.5px;
  line-height: 1.5;
}

@media (max-width: 560px) {
  .type-options {
    grid-template-columns: minmax(0, 1fr);
  }

  .type-option {
    flex-direction: row;
    align-items: center;
  }
}
</style>
