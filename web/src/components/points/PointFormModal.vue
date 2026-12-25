<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { AlertCircle, LoaderCircle } from 'lucide-vue-next'
import { createMonitoringPoint, updateMonitoringPoint } from '@/api'
import type { MonitoringPoint } from '@/api/types'
import { getErrorMessage } from '@/api/http'
import BaseModal from '@/components/ui/BaseModal.vue'

const props = withDefaults(
  defineProps<{
    open: boolean
    mode: 'create' | 'edit'
    point?: MonitoringPoint | null
  }>(),
  {
    point: null,
  },
)

const emit = defineEmits<{
  close: []
  saved: [point: MonitoringPoint]
}>()

const form = reactive({
  name: '',
  description: '',
  x: '0',
  y: '0',
  z: '0',
})

const errors = reactive({
  name: '',
  description: '',
  x: '',
  y: '',
  z: '',
})

const serverError = ref('')
const saving = ref(false)

function resetForm(): void {
  const current = props.point
  const isEdit = props.mode === 'edit' && current
  form.name = isEdit ? current.name : ''
  form.description = isEdit ? (current.description ?? '') : ''
  form.x = isEdit ? String(current.x) : '0'
  form.y = isEdit ? String(current.y) : '0'
  form.z = isEdit ? String(current.z) : '0'
  errors.name = ''
  errors.description = ''
  errors.x = ''
  errors.y = ''
  errors.z = ''
  serverError.value = ''
}

watch(
  () => [props.open, props.mode, props.point?.id] as const,
  ([isOpen]) => {
    if (isOpen) resetForm()
  },
  { immediate: true },
)

function validateCoordinate(label: string, raw: string): string {
  const text = String(raw).trim()
  if (!text) return `请输入 ${label} 坐标`
  const value = Number(text)
  if (!Number.isFinite(value)) return `${label} 坐标必须为有限数字`
  return ''
}

function validate(): boolean {
  const name = form.name.trim()
  if (!name) {
    errors.name = '请输入监测点名称'
  } else if (name.length > 100) {
    errors.name = '名称不能超过 100 个字符'
  } else {
    errors.name = ''
  }

  errors.description = form.description.length > 300 ? '说明不能超过 300 个字符' : ''
  errors.x = validateCoordinate('X', form.x)
  errors.y = validateCoordinate('Y', form.y)
  errors.z = validateCoordinate('Z', form.z)

  return (
    !errors.name &&
    !errors.description &&
    !errors.x &&
    !errors.y &&
    !errors.z
  )
}

async function handleSubmit(): Promise<void> {
  if (saving.value || !validate()) return
  saving.value = true
  serverError.value = ''

  const payload = {
    name: form.name.trim(),
    description: form.description.trim(),
    x: Number(form.x),
    y: Number(form.y),
    z: Number(form.z),
  }

  try {
    const saved =
      props.mode === 'create'
        ? await createMonitoringPoint(payload)
        : await updateMonitoringPoint(props.point?.id ?? '', payload)
    emit('saved', saved)
    emit('close')
  } catch (error) {
    serverError.value = getErrorMessage(
      error,
      props.mode === 'create' ? '创建监测点失败，请稍后重试' : '保存监测点失败，请稍后重试',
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
    :title="mode === 'create' ? '新增监测点' : '编辑监测点'"
    :subtitle="
      mode === 'create'
        ? '创建工地内的监测点位，后续可将环境传感器、喷淋器与摄像头绑定到该点位。'
        : '修改点位名称、说明或三维坐标，保存后同步用于三维现场定位。'
    "
    :close-on-overlay="!saving"
    :close-on-esc="!saving"
    :show-close="!saving"
    @close="handleClose"
  >
    <form id="point-form" class="point-form" novalidate @submit.prevent="handleSubmit">
      <div class="field">
        <label class="field-label" for="point-name">
          监测点名称 <span class="required" aria-hidden="true">*</span>
        </label>
        <input
          id="point-name"
          v-model="form.name"
          class="input"
          type="text"
          maxlength="100"
          placeholder="例如：材料堆场、主入口、塔吊作业区"
          :aria-invalid="Boolean(errors.name)"
          :disabled="saving"
          autocomplete="off"
        />
        <span v-if="errors.name" class="field-error">{{ errors.name }}</span>
        <span v-else class="field-hint">名称在工地内唯一，最多 100 个字符。</span>
      </div>

      <div class="field">
        <label class="field-label" for="point-description">点位说明</label>
        <textarea
          id="point-description"
          v-model="form.description"
          class="textarea"
          rows="2"
          placeholder="可选：描述该点位的作业内容或风险特征"
          :aria-invalid="Boolean(errors.description)"
          :disabled="saving"
        />
        <div class="desc-foot">
          <span v-if="errors.description" class="field-error">{{ errors.description }}</span>
          <span v-else class="field-hint">可选，用于现场人员识别点位。</span>
          <span class="char-count num">{{ form.description.length }} / 300</span>
        </div>
      </div>

      <fieldset class="coords-fieldset">
        <legend class="field-label">
          三维坐标（米） <span class="required" aria-hidden="true">*</span>
        </legend>
        <div class="coords-grid">
          <label class="field">
            <span class="coord-label">X 坐标</span>
            <div class="input-with-unit">
              <input
                v-model="form.x"
                class="input"
                type="number"
                step="0.1"
                placeholder="0"
                :aria-invalid="Boolean(errors.x)"
                :disabled="saving"
              />
              <span>m</span>
            </div>
            <span v-if="errors.x" class="field-error">{{ errors.x }}</span>
          </label>

          <label class="field">
            <span class="coord-label">Y 坐标</span>
            <div class="input-with-unit">
              <input
                v-model="form.y"
                class="input"
                type="number"
                step="0.1"
                placeholder="0"
                :aria-invalid="Boolean(errors.y)"
                :disabled="saving"
              />
              <span>m</span>
            </div>
            <span v-if="errors.y" class="field-error">{{ errors.y }}</span>
          </label>

          <label class="field">
            <span class="coord-label">Z 坐标</span>
            <div class="input-with-unit">
              <input
                v-model="form.z"
                class="input"
                type="number"
                step="0.1"
                placeholder="0"
                :aria-invalid="Boolean(errors.z)"
                :disabled="saving"
              />
              <span>m</span>
            </div>
            <span v-if="errors.z" class="field-error">{{ errors.z }}</span>
          </label>
        </div>
        <p class="field-hint coords-hint">
          坐标采用场地坐标系，+Y 向上；X 与 Z 决定监测点在三维现场中的水平位置。
        </p>
      </fieldset>

      <div v-if="serverError" class="inline-alert inline-alert--error" role="alert">
        <AlertCircle :size="16" aria-hidden="true" />
        <span>{{ serverError }}</span>
      </div>
    </form>

    <template #footer>
      <button type="button" class="btn btn--secondary" :disabled="saving" @click="handleClose">
        取消
      </button>
      <button type="submit" form="point-form" class="btn btn--primary" :disabled="saving">
        <LoaderCircle v-if="saving" :size="15" class="spin" aria-hidden="true" />
        {{ saving ? '正在保存…' : mode === 'create' ? '创建监测点' : '保存修改' }}
      </button>
    </template>
  </BaseModal>
</template>

<style scoped>
.point-form {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.required {
  color: var(--amber);
}

.desc-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.char-count {
  color: var(--text-faint);
  font-size: 11px;
  white-space: nowrap;
}

.coords-fieldset {
  margin: 0;
  padding: 13px 14px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: rgba(8, 19, 33, 0.42);
}

.coords-fieldset legend {
  padding: 0 5px;
  margin-left: -5px;
}

.coords-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.coord-label {
  color: var(--text-muted);
  font-size: 11.5px;
  font-weight: 500;
}

.coords-grid .input {
  min-height: 36px;
  padding-right: 32px;
  font-variant-numeric: tabular-nums;
}

.coords-grid .input-with-unit > span {
  right: 9px;
  font-size: 11px;
}

.coords-grid .field-error {
  font-size: 11px;
  line-height: 1.4;
}

.coords-hint {
  margin-top: 10px;
}

@media (max-width: 520px) {
  .coords-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
