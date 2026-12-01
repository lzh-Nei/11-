<template>
  <!-- 能力指标画像：各评分指标平均分雷达 + 强弱项排序 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>能力指标画像</h3>
        <p>{{ subtitle }}</p>
      </div>
      <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!metricRows.length"
      description="暂无指标得分数据——评价出分后自动生成指标画像"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="评分指标" :value="metricRows.length" unit="项" />
        <StatCard label="优势指标" :value="metricRows[0].metricName" :footnote="`平均 ${format(metricRows[0].avgScore)} 分`" />
        <StatCard
          label="待提升指标"
          :value="metricRows[metricRows.length - 1].metricName"
          :footnote="`平均 ${format(metricRows[metricRows.length - 1].avgScore)} 分`"
        />
        <StatCard label="指标均分" :value="overallAvg" footnote="各指标平均分的算术平均" />
      </div>

      <div class="chart-grid">
        <ChartPanel title="指标雷达" hint="满分 100">
          <DimensionRadar :scores="radarScores" :size="300" />
        </ChartPanel>
        <ChartPanel title="指标均分排序" hint="由高到低">
          <div class="bar-list">
            <div v-for="item in metricRows" :key="item.metricName" class="bar-row">
              <span class="bar-label" :title="item.metricName">{{ item.metricName }}</span>
              <div class="bar-track">
                <i :style="{ width: barWidth(Number(item.avgScore) || 0, 100) }"></i>
              </div>
              <b class="bar-count">{{ format(item.avgScore) }}</b>
            </div>
          </div>
        </ChartPanel>
      </div>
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
import DimensionRadar from '@/components/ui/DimensionRadar.vue'

const props = defineProps<{ role: 'STUDENT' | 'TEACHER' }>()
const isTeacher = computed(() => props.role === 'TEACHER')
const { overview, loading, error, load } = useReportOverview(props.role)

const metricRows = computed(() =>
  [...(overview.value?.metricRadar ?? [])]
    .filter((item) => item.avgScore != null)
    .sort((a, b) => (Number(b.avgScore) || 0) - (Number(a.avgScore) || 0))
)
const radarScores = computed<Record<string, number>>(() =>
  Object.fromEntries(metricRows.value.map((item) => [item.metricName, Number(item.avgScore) || 0]))
)
const overallAvg = computed(() => {
  if (!metricRows.value.length) return '—'
  const sum = metricRows.value.reduce((acc, item) => acc + (Number(item.avgScore) || 0), 0)
  return (sum / metricRows.value.length).toFixed(1)
})
const subtitle = computed(() =>
  isTeacher.value
    ? '按评分指标汇总你所负责班级的平均表现，定位普遍薄弱的能力维度'
    : '查看你本人在各评分指标上的平均表现，找出优势与待提升维度'
)

function format(value: number | null | undefined): string {
  return value == null ? '—' : (Number(value) || 0).toFixed(1)
}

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
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: var(--aies-gap);
}
.chart-grid {
  display: grid;
  grid-template-columns: 0.9fr 1.1fr;
  gap: var(--aies-gap);
}
@media (max-width: 992px) {
  .chart-grid {
    grid-template-columns: 1fr;
  }
}
.bar-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 4px 0;
}
.bar-row {
  display: grid;
  grid-template-columns: 110px 1fr 44px;
  align-items: center;
  gap: 10px;
}
.bar-label {
  font-size: 12.5px;
  color: var(--aies-ink3);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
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
