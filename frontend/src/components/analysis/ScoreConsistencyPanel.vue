<template>
  <!-- 评分一致性分析（教师）：AI 初评与教师复核改分的分差分布 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>评分一致性分析</h3>
        <p>对照 AI 初评与教师复核结果的差值分布，评估评分尺度稳定性</p>
      </div>
      <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!reviewedDist.length"
      description="暂无复核改分记录——完成教师复核后自动统计评分差值"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="已复核样本" :value="gapTotal" unit="份" />
        <StatCard label="主要差值区间" :value="topGap.range || '—'" :footnote="topGapText" />
        <StatCard label="高度一致占比" :value="`${closeRate}%`" footnote="分差 ≤ 5 分" />
        <StatCard label="较大差值占比" :value="`${largeRate}%`" footnote="分差 > 10 分" />
      </div>

      <ChartPanel title="评分差值分布" hint="按复核后与 AI 初评的分差区间统计">
        <div class="bar-list">
          <div v-for="item in gapDist" :key="item.range" class="bar-row">
            <span class="bar-label">{{ item.range }}</span>
            <div class="bar-track">
              <i :style="{ width: barWidth(item.count, maxGap) }"></i>
            </div>
            <b class="bar-count">{{ item.count }}</b>
          </div>
        </div>
      </ChartPanel>

      <el-alert type="info" :closable="false" show-icon>
        <template #title>
          差值集中在零附近说明 AI 初评与教师判断一致；大差值占比偏高时，建议检查评分提示词中的指标说明与权重。
        </template>
      </el-alert>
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

const { overview, loading, error, load } = useReportOverview('TEACHER')

const gapDist = computed(() => overview.value?.scoreGapDist ?? [])
/** 分差统计只以真正完成复核的提交为分母，「无复核」单列展示 */
const reviewedDist = computed(() => gapDist.value.filter((item) => item.range !== '无复核'))
const gapTotal = computed(() => reviewedDist.value.reduce((sum, item) => sum + item.count, 0))
const maxGap = computed(() => Math.max(1, ...gapDist.value.map((item) => item.count)))
const topGap = computed(() =>
  reviewedDist.value.reduce((best, item) => (item.count > best.count ? item : best), {
    range: '',
    count: -1
  })
)
const topGapText = computed(() => {
  if (topGap.value.count < 0) return ''
  const pct = gapTotal.value ? Math.round((topGap.value.count / gapTotal.value) * 100) : 0
  return `占已复核样本的 ${pct}%`
})
const closeCount = computed(
  () => reviewedDist.value.find((item) => item.range === '≤5')?.count ?? 0
)
const closeRate = computed(() =>
  gapTotal.value ? Math.round((closeCount.value / gapTotal.value) * 100) : 0
)
const largeRate = computed(() => {
  if (!gapTotal.value) return 0
  const large = reviewedDist.value
    .filter((item) => item.range === '11-20' || item.range === '>20')
    .reduce((sum, item) => sum + item.count, 0)
  return Math.round((large / gapTotal.value) * 100)
})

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
  background: var(--aies-teal);
  transition: width var(--aies-t);
}
.bar-count {
  font: 600 12px var(--aies-mono, monospace);
  color: var(--aies-ink2);
  text-align: right;
}
</style>
