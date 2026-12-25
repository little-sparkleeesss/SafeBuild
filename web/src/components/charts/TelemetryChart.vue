<script setup lang="ts">
import { computed, ref } from 'vue'
import { Activity, ChartLine, RefreshCw, Table2 } from 'lucide-vue-next'
import type { EChartsOption } from 'echarts'
import BaseChart from '@/components/charts/BaseChart.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import type { MetricKey, TelemetryInterval, TelemetrySample } from '@/api/types'
import {
  METRIC_META,
  formatChartAxisTime,
  formatDateTime,
  formatMetricValue,
  formatNumber,
} from '@/utils/format'

const props = withDefaults(
  defineProps<{
    points: TelemetrySample[]
    metric: MetricKey
    interval: TelemetryInterval
    rangeMs: number
    from?: number
    to?: number
    loading?: boolean
    error?: string | null
    height?: number
    emptyTitle?: string
    emptyDescription?: string
  }>(),
  {
    from: undefined,
    to: undefined,
    loading: false,
    error: null,
    height: 260,
    emptyTitle: '暂无遥测数据',
    emptyDescription: '所选时间范围内还没有收到该设备的上报数据。',
  },
)

const emit = defineEmits<{
  retry: []
}>()

const INTERVAL_LABELS: Record<TelemetryInterval, string> = {
  raw: '原始值',
  '1m': '1 分钟均值',
  '5m': '5 分钟均值',
}

const showTable = ref(false)

const meta = computed(() => METRIC_META[props.metric])
const intervalLabel = computed(() => INTERVAL_LABELS[props.interval])

const axisMin = computed(() => {
  if (props.from !== undefined) return props.from
  if (props.points.length === 0) return undefined
  return props.points[0]?.ts
})

const axisMax = computed(() => {
  const lastTs = props.points.length > 0 ? props.points[props.points.length - 1]?.ts : undefined
  const base = props.to
  if (base !== undefined && lastTs !== undefined) return Math.max(base, lastTs)
  return base ?? lastTs
})

function hexToRgba(hex: string, alpha: number): string {
  const normalized = hex.replace('#', '')
  const value = normalized.length === 3 ? normalized.split('').map((c) => c + c).join('') : normalized
  const num = Number.parseInt(value, 16)
  if (!Number.isFinite(num)) return hex
  const r = (num >> 16) & 255
  const g = (num >> 8) & 255
  const b = num & 255
  return `rgba(${r}, ${g}, ${b}, ${alpha})`
}

const chartOption = computed<EChartsOption>(() => {
  const m = meta.value
  const data = props.points.map((point) => [point.ts, point.value])
  const singlePoint = data.length <= 1

  const option = {
    animation: true,
    animationDuration: 260,
    animationDurationUpdate: 0,
    backgroundColor: 'transparent',
    grid: {
      left: 6,
      right: 14,
      top: 14,
      bottom: 4,
      containLabel: true,
    },
    tooltip: {
      trigger: 'axis',
      confine: true,
      backgroundColor: '#0b1a2c',
      borderColor: 'rgba(143, 173, 205, 0.3)',
      borderWidth: 1,
      padding: [10, 12],
      textStyle: {
        color: '#dfe9f4',
        fontSize: 12,
        fontFamily: '"IBM Plex Sans Variable", "Noto Sans SC", sans-serif',
      },
      axisPointer: {
        type: 'line',
        lineStyle: {
          color: 'rgba(198, 214, 232, 0.35)',
          width: 1,
          type: 'dashed',
        },
      },
      formatter: (params: unknown) => {
        const list = Array.isArray(params) ? params : [params]
        const first = list[0] as { value?: unknown } | undefined
        const pair = first?.value
        if (!Array.isArray(pair)) return ''
        const ts = Number(pair[0])
        const value = Number(pair[1])
        if (!Number.isFinite(ts) || !Number.isFinite(value)) return ''
        return [
          '<div style="min-width:156px">',
          `<div style="color:#8195ad;font-size:11px;line-height:1.4;margin-bottom:5px">${formatDateTime(ts)}</div>`,
          '<div style="display:flex;align-items:center;gap:6px;font-size:12px;color:#b6c6d8">',
          `<span style="width:7px;height:7px;border-radius:50%;background:${m.color};display:inline-block"></span>`,
          `<span>${m.shortLabel} · ${intervalLabel.value}</span>`,
          '</div>',
          `<div style="margin-top:3px;font-size:17px;font-weight:650;color:#f1f6fb;font-variant-numeric:tabular-nums">${formatMetricValue(m.key, value)} <span style="font-size:11px;font-weight:500;color:#8195ad">${m.unit}</span></div>`,
          '</div>',
        ].join('')
      },
    },
    xAxis: {
      type: 'time',
      boundaryGap: false,
      min: axisMin.value,
      max: axisMax.value,
      axisLine: { lineStyle: { color: 'rgba(143, 173, 205, 0.22)' } },
      axisTick: { show: false },
      axisLabel: {
        color: '#8195ad',
        fontSize: 11,
        hideOverlap: true,
        margin: 10,
        formatter: (value: number) => formatChartAxisTime(Number(value), props.rangeMs),
      },
      splitLine: { show: false },
    },
    yAxis: {
      type: 'value',
      scale: true,
      splitNumber: 4,
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: {
        color: '#8195ad',
        fontSize: 11,
        margin: 10,
        formatter: (value: number) => {
          const n = Number(value)
          if (!Number.isFinite(n)) return ''
          if (Math.abs(n) >= 100 || Number.isInteger(n)) return String(Math.round(n))
          return n.toFixed(1)
        },
      },
      splitLine: {
        lineStyle: {
          color: 'rgba(143, 173, 205, 0.1)',
          type: 'dashed',
        },
      },
    },
    series: [
      {
        name: m.shortLabel,
        type: 'line',
        data,
        smooth: false,
        showSymbol: singlePoint,
        symbol: 'circle',
        symbolSize: 8,
        sampling: data.length > 1200 ? 'lttb' : undefined,
        lineStyle: {
          color: m.color,
          width: 2,
          cap: 'round',
          join: 'round',
        },
        itemStyle: {
          color: m.color,
          borderColor: '#0b1a2c',
          borderWidth: 2,
        },
        emphasis: {
          focus: 'series',
          scale: 1.25,
        },
        areaStyle: {
          color: {
            type: 'linear',
            x: 0,
            y: 0,
            x2: 0,
            y2: 1,
            colorStops: [
              { offset: 0, color: hexToRgba(m.color, 0.24) },
              { offset: 0.7, color: hexToRgba(m.color, 0.05) },
              { offset: 1, color: hexToRgba(m.color, 0) },
            ],
          },
        },
      },
    ],
  }
  return option as unknown as EChartsOption
})

const chartAriaLabel = computed(() => {
  const first = props.points[0]
  const last = props.points[props.points.length - 1]
  if (!first || !last) return `${meta.value.label}趋势图，暂无数据`
  return `${meta.value.label}趋势图，${formatDateTime(first.ts)} 至 ${formatDateTime(last.ts)}，共 ${props.points.length} 个数据点，单位 ${meta.value.unit}`
})

const tableRows = computed(() => props.points.slice(-100).reverse())
const latestValue = computed(() => {
  const last = props.points[props.points.length - 1]
  return last ? last.value : null
})
const averageValue = computed(() => {
  if (props.points.length === 0) return null
  const sum = props.points.reduce((acc, item) => acc + item.value, 0)
  return sum / props.points.length
})
const maxValue = computed(() => {
  if (props.points.length === 0) return null
  return props.points.reduce((max, item) => Math.max(max, item.value), -Infinity)
})
</script>

<template>
  <div class="telemetry-chart">
    <div class="chart-stage" :style="{ height: `${height}px` }">
      <div v-show="!showTable" class="chart-canvas">
        <BaseChart :option="chartOption" :chart-label="chartAriaLabel" />
      </div>

      <div v-if="showTable" class="chart-table-pane" role="region" aria-label="遥测数据表" tabindex="0">
        <table class="chart-data-table">
          <caption class="visually-hidden">
            {{ meta.label }} 数据表，最新 100 条
          </caption>
          <thead>
            <tr>
              <th scope="col">时间</th>
              <th scope="col" class="align-right">数值（{{ meta.unit }}）</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in tableRows" :key="row.ts">
              <td class="num">{{ formatDateTime(row.ts) }}</td>
              <td class="num align-right">{{ formatMetricValue(metric, row.value) }}</td>
            </tr>
          </tbody>
        </table>
      </div>

      <div v-if="loading && points.length === 0" class="chart-overlay" role="status">
        <RefreshCw :size="20" class="spin" aria-hidden="true" />
        <span>正在加载遥测数据…</span>
      </div>

      <div v-else-if="error" class="chart-overlay chart-overlay--solid">
        <ErrorState :message="error" compact @retry="emit('retry')" />
      </div>

      <div v-else-if="!loading && points.length === 0" class="chart-overlay chart-overlay--solid">
        <EmptyState :title="emptyTitle" :description="emptyDescription" :icon="Activity" compact />
      </div>

      <button
        v-if="points.length > 0 && !error"
        type="button"
        class="chart-view-toggle"
        :aria-pressed="showTable"
        @click="showTable = !showTable"
      >
        <component :is="showTable ? ChartLine : Table2" :size="13" aria-hidden="true" />
        {{ showTable ? '返回图表' : '数据表' }}
      </button>

      <span v-if="loading && points.length > 0" class="chart-updating" role="status">
        <RefreshCw :size="12" class="spin" aria-hidden="true" />
        更新中
      </span>
    </div>

    <div v-if="points.length > 0 && !error" class="chart-summary">
      <div class="chart-summary-item">
        <span class="summary-label">最新</span>
        <span class="summary-value num">
          {{ formatMetricValue(metric, latestValue) }}
          <small>{{ meta.unit }}</small>
        </span>
      </div>
      <div class="chart-summary-item">
        <span class="summary-label">区间均值</span>
        <span class="summary-value num">
          {{ averageValue === null ? '—' : formatNumber(averageValue, 1) }}
          <small>{{ meta.unit }}</small>
        </span>
      </div>
      <div class="chart-summary-item">
        <span class="summary-label">区间峰值</span>
        <span class="summary-value num">
          {{ formatMetricValue(metric, maxValue) }}
          <small>{{ meta.unit }}</small>
        </span>
      </div>
      <div class="chart-summary-item chart-summary-item--end">
        <span class="summary-label">数据点</span>
        <span class="summary-value num">
          {{ points.length }}
          <small>个 · {{ intervalLabel }}</small>
        </span>
      </div>
    </div>
  </div>
</template>

<style scoped>
.telemetry-chart {
  min-width: 0;
}

.chart-stage {
  position: relative;
  min-width: 0;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background:
    linear-gradient(180deg, rgba(16, 34, 56, 0.55), rgba(8, 19, 33, 0.5)),
    var(--bg-input);
  overflow: hidden;
}

.chart-canvas {
  width: 100%;
  height: 100%;
  padding: 6px 4px 0;
}

.chart-table-pane {
  height: 100%;
  overflow: auto;
  padding: 4px 0;
}

.chart-data-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
}

.chart-data-table th {
  position: sticky;
  top: 0;
  z-index: 1;
  padding: 8px 14px;
  background: #102238;
  border-bottom: 1px solid var(--border-subtle);
  color: var(--text-muted);
  font-size: 11.5px;
  font-weight: 600;
  text-align: left;
}

.chart-data-table td {
  padding: 7px 14px;
  border-bottom: 1px solid rgba(143, 173, 205, 0.08);
  color: var(--text-secondary);
}

.chart-data-table .align-right {
  text-align: right;
}

.chart-data-table tbody tr:hover {
  background: rgba(143, 173, 205, 0.06);
}

.chart-overlay {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--text-muted);
  font-size: 12.5px;
  background: rgba(8, 19, 33, 0.6);
  backdrop-filter: blur(1px);
}

.chart-overlay--solid {
  background: rgba(10, 23, 40, 0.88);
  padding: 12px;
}

.chart-overlay--solid :deep(.error-state),
.chart-overlay--solid :deep(.empty-state) {
  width: 100%;
}

.chart-view-toggle {
  position: absolute;
  top: 8px;
  right: 8px;
  z-index: 2;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  min-height: 25px;
  padding: 0 8px;
  border: 1px solid var(--border-subtle);
  border-radius: 5px;
  background: rgba(9, 23, 40, 0.86);
  color: var(--text-muted);
  font-size: 11.5px;
  backdrop-filter: blur(4px);
  transition:
    color var(--speed-fast) ease,
    border-color var(--speed-fast) ease,
    background-color var(--speed-fast) ease;
}

.chart-view-toggle:hover {
  color: var(--text-primary);
  border-color: var(--border-default);
  background: rgba(16, 34, 56, 0.95);
}

.chart-updating {
  position: absolute;
  top: 10px;
  left: 10px;
  z-index: 2;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 8px;
  border: 1px solid var(--border-subtle);
  border-radius: 999px;
  background: rgba(9, 23, 40, 0.86);
  color: var(--text-muted);
  font-size: 11px;
}

.chart-summary {
  display: flex;
  align-items: stretch;
  gap: 20px;
  flex-wrap: wrap;
  padding: 12px 4px 0;
}

.chart-summary-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 96px;
}

.chart-summary-item--end {
  margin-left: auto;
  align-items: flex-end;
  text-align: right;
}

.summary-label {
  color: var(--text-muted);
  font-size: 11.5px;
}

.summary-value {
  color: var(--text-primary);
  font-size: 15px;
  font-weight: 600;
  line-height: 1.3;
}

.summary-value small {
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 450;
}

@media (max-width: 640px) {
  .chart-summary {
    gap: 12px 18px;
  }

  .chart-summary-item--end {
    margin-left: 0;
    align-items: flex-start;
    text-align: left;
  }
}
</style>
