<template>
  <!-- 成绩区间分布：总分分布 + （教师）AI 与教师评分差值分布 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>成绩区间分布</h3>
        <p>{{ subtitle }}</p>
      </div>
      <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState v-else-if="!sampleCount" description="暂无成绩分布数据——评价出分后自动统计" />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="成绩样本" :value="sampleCount" unit="份" />
        <StatCard label="占比最高区间" :value="topRange.range || '—'" :footnote="topRangeText" />
        <StatCard
          label="覆盖区间"
          :value="`${filledRanges}/${scoreDist.length}`"
          footnote="存在成绩的分数段"
        />
        <StatCard label="平均区间份数" :value="avgPerRange" unit="份" />
      </div>

      <ChartPanel title="总分分布" hint="按总分区间统计份数">
        <div class="bar-list">
          <div v-for="item in scoreDist" :key="item.range" class="bar-row">
            <span class="bar-label">{{ item.range }}</span>
            <div class="bar-track">
              <i :style="{ width: barWidth(item.count, maxScore) }"></i>
            </div>
            <b class="bar-count">{{ item.count }}</b>
          </div>
        </div>
      </ChartPanel>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted } from 'vue'
import { useReportOverview } from '@/composables/useReportOverview'
import { barWidth } from '@/utils/reportStats'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'

const props = defineProps<{ role: 'STUDENT' | 'TEACHER' }>()
const isTeacher = computed(() => props.role === 'TEACHER')
const { overview, loading, error, load } = useReportOverview(props.role)

const scoreDist = computed(() => overview.value?.scoreDist ?? [])
const sampleCount = computed(() => scoreDist.value.reduce((sum, item) => sum + item.count, 0))
const filledRanges = computed(() => scoreDist.value.filter((item) => item.count > 0).length)
const maxScore = computed(() => Math.max(1, ...scoreDist.value.map((item) => item.count)))
const avgPerRange = computed(() =>
  scoreDist.value.length ? (sampleCount.value / scoreDist.value.length).toFixed(1) : '—'
)
const topRange = computed(() =>
  scoreDist.value.reduce((best, item) => (item.count > (best.count ?? -1) ? item : best), {
    range: '',
    count: -1
  })
)
const topRangeText = computed(() => {
  if (topRange.value.count < 0) return ''
  const pct = sampleCount.value ? Math.round((topRange.value.count / sampleCount.value) * 100) : 0
  return `占全部成绩的 ${pct}%`
})
const subtitle = computed(() =>
  isTeacher.value
    ? '查看你所负责任务的总分区间分布与复核改分差值，辅助判断评分尺度是否稳定'
    : '查看你本人历次成绩的区间分布，了解自己在各分数段的集中程度'
)

onMounted(load)
</script>

<style scoped>
.analysis-page {
  display: flex;
  flex-direction: column;
  gap: var(--aies-gap);
}
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.page-head h3 {
  margin: 0;
  font-size: 15px;
  color: var(--aies-ink);
}
.page-head p {
  margin: 4px 0 0;
  font-size: 12.5px;
  line-height: 1.7;
  color: var(--aies-ink3);
}
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(160px, 1fr));
  gap: var(--aies-gap);
}
.bar-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 4px 0;
}
.bar-row {
  display: grid;
  grid-template-columns: 96px 1fr 40px;
  align-items: center;
  gap: 10px;
}
.bar-label {
  font-size: 12.5px;
  color: var(--aies-ink3);
}
.bar-track {
  height: 10px;
  border-radius: 999px;
  background: var(--aies-paper);
  overflow: hidden;
}
.bar-track i {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: var(--aies-brand);
  transition: width var(--aies-t);
}
.bar-count {
  font: 600 12px var(--aies-mono, monospace);
  color: var(--aies-ink2);
  text-align: right;
}
</style>
