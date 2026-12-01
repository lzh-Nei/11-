<template>
  <!-- 成绩趋势（轻量 SVG 折线，不引入图表库依赖） -->
  <div class="score-trend">
    <svg viewBox="0 0 560 200" role="img" aria-label="历次任务得分趋势">
      <line v-for="line in gridLines" :key="line" x1="46" :y1="line" x2="548" :y2="line" class="grid" />
      <text x="6" y="28" class="axis">{{ maxScore }}</text>
      <text x="6" y="182" class="axis">{{ minScore }}</text>
      <polyline :points="polyline" class="line" />
      <circle v-for="(p, i) in geometry" :key="i" :cx="p.x" :cy="p.y" r="4" class="dot">
        <title>{{ p.label }}：{{ p.score }} 分</title>
      </circle>
      <text
        v-for="(p, i) in labelPoints"
        :key="`label-${i}`"
        :x="p.x"
        y="196"
        class="label"
        text-anchor="middle"
      >
        {{ p.label }}
      </text>
    </svg>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'

interface ScorePoint {
  label: string
  score: number
}

const props = defineProps<{ points: ScorePoint[] }>()

const WIDTH = 560
const HEIGHT = 200
const PAD_X = 46
const PAD_Y = 24

const scores = computed(() => props.points.map((p) => p.score))
const minScore = computed(() => Math.min(...scores.value))
const maxScore = computed(() => Math.max(...scores.value))
const gridLines = computed(() => [PAD_Y, HEIGHT / 2, HEIGHT - PAD_Y])

const geometry = computed(() => {
  const list = props.points
  if (!list.length) return []
  const span = maxScore.value - minScore.value || 1
  const step = list.length > 1 ? (WIDTH - PAD_X * 2) / (list.length - 1) : 0
  return list.map((point, index) => ({
    ...point,
    x: PAD_X + step * index,
    y: HEIGHT - PAD_Y - ((point.score - minScore.value) / span) * (HEIGHT - PAD_Y * 2)
  }))
})

const polyline = computed(() => geometry.value.map((p) => `${p.x},${p.y}`).join(' '))

/** 点过多时只标注首尾，避免标签重叠 */
const labelPoints = computed(() => {
  const list = geometry.value
  if (list.length <= 6) return list
  return [list[0], list[list.length - 1]]
})
</script>

<style scoped>
.score-trend svg {
  display: block;
  width: 100%;
  height: auto;
}
.grid {
  stroke: var(--aies-border);
  stroke-dasharray: 4 4;
}
.axis {
  font-size: 11px;
  fill: var(--aies-ink3);
}
.line {
  fill: none;
  stroke: var(--aies-brand);
  stroke-width: 2;
  stroke-linejoin: round;
  stroke-linecap: round;
}
.dot {
  fill: var(--aies-brand);
  stroke: var(--aies-surface);
  stroke-width: 2;
}
.label {
  font-size: 10.5px;
  fill: var(--aies-ink3);
}
</style>
