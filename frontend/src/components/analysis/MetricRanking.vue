<template>
  <div
    ref="host"
    class="metrics"
    :style="{ height: Math.max(244, rows.length * 40 + 40) + 'px' }"
    role="img"
    :aria-label="rows.map((r) => r.metricName + ' ' + Number(r.avgScore).toFixed(1) + '分').join('，')"
  />
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { init, use, type ECharts } from 'echarts/core'
import { BarChart } from 'echarts/charts'
import { GridComponent, TooltipComponent } from 'echarts/components'
import { SVGRenderer } from 'echarts/renderers'

use([BarChart, GridComponent, TooltipComponent, SVGRenderer])
const props = defineProps<{ rows: { metricName: string; avgScore?: number | null }[] }>()
const host = ref<HTMLDivElement>()
let chart: ECharts | undefined
let observer: ResizeObserver | undefined

function render() {
  const el = host.value
  if (!el || !el.clientWidth) return
  if (!chart) chart = init(el, undefined, { renderer: 'svg' })
  else chart.resize()
  const width = Math.min(140, Math.floor(el.clientWidth * 0.32))
  const colors = getComputedStyle(el)
  const ink = colors.getPropertyValue('--aies-ink').trim() || '#292524'
  const edge = colors.getPropertyValue('--aies-border').trim() || '#e7e5e4'
  chart.setOption(
    {
      animation: false,
      grid: { left: width + 8, right: 44, top: 8, bottom: 32, outerBoundsMode: 'none' },
      tooltip: { trigger: 'axis', renderMode: 'richText', confine: true, axisPointer: { type: 'shadow' } },
      xAxis: {
        type: 'value',
        min: 0,
        max: 100,
        interval: el.clientWidth < 380 ? 50 : 25,
        axisLabel: { color: ink },
        splitLine: { lineStyle: { color: edge, type: 'dashed' } }
      },
      yAxis: {
        type: 'category',
        inverse: true,
        data: props.rows.map((r) => r.metricName),
        axisLabel: { width, overflow: 'truncate', interval: 0, color: ink },
        axisLine: { show: false },
        axisTick: { show: false }
      },
      series: [
        {
          name: '平均分',
          type: 'bar',
          barMaxWidth: 16,
          showBackground: true,
          backgroundStyle: { color: edge, opacity: 0.38, borderRadius: 5 },
          label: {
            show: true,
            position: 'right',
            color: ink,
            formatter: ({ value }: { value: number }) => Number(value).toFixed(1)
          },
          itemStyle: { color: '#b45309', borderRadius: 5 },
          data: props.rows.map((r) => Number(r.avgScore) || 0)
        }
      ]
    },
    true
  )
}

onMounted(() => {
  observer = new ResizeObserver(render)
  observer.observe(host.value!)
  render()
})
watch(() => props.rows, render, { deep: true, flush: 'post' })
onBeforeUnmount(() => {
  observer?.disconnect()
  chart?.dispose()
  chart = undefined
})
</script>

<style scoped>
.metrics {
  width: 100%;
  min-width: 0;
}
</style>
