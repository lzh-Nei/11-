<template>
  <div ref="host" class="score-trend" role="img" aria-label="分数趋势"></div>
</template>
<script setup lang="ts">
import { onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { init, use, type ECharts } from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, TooltipComponent } from 'echarts/components'
import { SVGRenderer } from 'echarts/renderers'
use([LineChart, GridComponent, TooltipComponent, SVGRenderer])
const props = defineProps<{ rows: {label: string; value: number}[] }>()
const host = ref<HTMLElement>()
let chart: ECharts | undefined
let observer: ResizeObserver | undefined
let previous = ''
function draw() {
  const key = JSON.stringify(props.rows)
  if (!chart || previous === key) return
  chart.setOption({
    animation: false,
    grid: { top: 22, bottom: 24, left: 36, right: 12 },
    tooltip: { trigger: 'axis', renderMode: 'richText', confine: true },
    xAxis: { type: 'category', data: props.rows.map(r => r.label), axisLabel: { color: '#bae6fd', hideOverlap: true } },
    yAxis: { type: 'value', min: 0, max: 100, splitNumber: 2, axisLabel: { color: '#bae6fd' },
      splitLine: { lineStyle: { color: '#204561' } } },
    series: [{ id: 'scores', type: 'line', data: props.rows.map(r => r.value), symbolSize: 7,
      itemStyle: { color: '#22d3ee' }, areaStyle: { color: 'rgba(34,211,238,.18)' },
      label: { show: true, position: 'top', color: '#a5f3fc' } }]
  })
  previous = key
}
watch(() => props.rows, draw)
onMounted(() => {
  if (!host.value) return
  chart = init(host.value, undefined, { renderer: 'svg' })
  draw()
  observer = new ResizeObserver(() => chart?.resize())
  observer.observe(host.value)
})
onBeforeUnmount(() => {
  observer?.disconnect()
  chart?.dispose()
  chart = undefined
})
</script>
<style scoped>
.score-trend { width: 100%; flex: 1; min-height: 0; min-width: 0; }
</style>
