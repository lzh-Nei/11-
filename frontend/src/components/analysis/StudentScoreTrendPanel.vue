<template>
  <!-- 成绩变化趋势（学生）：按任务时间排列的历次得分与环比变化 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>成绩变化趋势</h3>
        <p>按任务发布时间排列本人已出分成绩，观察学习产出是否稳定提升</p>
      </div>
      <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="points.length < 2"
      description="至少需要两次已出分记录才能绘制趋势——继续完成并提交任务"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="已出分任务" :value="points.length" unit="次" />
        <StatCard label="最近得分" :value="points[points.length - 1].score" />
        <StatCard label="平均分" :value="avgScore" />
        <StatCard label="最高 / 最低" :value="`${maxScore} / ${minScore}`" />
      </div>

      <ChartPanel title="历次成绩曲线" hint="纵轴按当前成绩范围自适应">
        <ScoreTrend :points="points" />
      </ChartPanel>

      <ChartPanel title="任务成绩与环比" hint="较上一次出分的变化">
        <el-table :data="tableRows" stripe size="small">
          <el-table-column prop="label" label="任务" min-width="200" />
          <el-table-column label="得分" width="90">
            <template #default="{ row }"><b>{{ row.score }}</b></template>
          </el-table-column>
          <el-table-column label="较上次" width="110">
            <template #default="{ row }">
              <span v-if="row.delta == null" class="dim">—</span>
              <span v-else :class="row.delta >= 0 ? 'up' : 'down'">
                {{ row.delta >= 0 ? '+' : '' }}{{ row.delta.toFixed(1) }}
              </span>
            </template>
          </el-table-column>
          <el-table-column label="相对平均" width="110">
            <template #default="{ row }">
              <span :class="row.score >= Number(avgScore) ? 'up' : 'down'">
                {{ row.score >= Number(avgScore) ? '高于平均' : '低于平均' }}
              </span>
            </template>
          </el-table-column>
        </el-table>
      </ChartPanel>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { taskApi, type TaskInfo } from '@/api/task'
import { apiErrorMessage } from '@/utils/error'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'
import ScoreTrend from '@/components/business/ScoreTrend.vue'

const loading = ref(false)
const error = ref<string | null>(null)
const rows = ref<TaskInfo[]>([])

const scoredTasks = computed(() =>
  rows.value
    .filter((task) => task.myTotalScore != null)
    .sort((a, b) => {
      const left = new Date(a.publishTime || a.createTime).getTime()
      const right = new Date(b.publishTime || b.createTime).getTime()
      return left - right
    })
)
const points = computed(() =>
  scoredTasks.value.map((task) => ({
    label: task.title.length > 8 ? `${task.title.slice(0, 8)}…` : task.title,
    score: Number(task.myTotalScore)
  }))
)
const tableRows = computed(() =>
  scoredTasks.value.map((task, index) => {
    const score = Number(task.myTotalScore)
    const prev = index > 0 ? Number(scoredTasks.value[index - 1].myTotalScore) : null
    return {
      label: task.title,
      score,
      delta: prev == null ? null : score - prev
    }
  })
)
const avgScore = computed(() => {
  if (!points.value.length) return '—'
  const sum = points.value.reduce((acc, point) => acc + point.score, 0)
  return (sum / points.value.length).toFixed(1)
})
const maxScore = computed(() => Math.max(...points.value.map((point) => point.score)))
const minScore = computed(() => Math.min(...points.value.map((point) => point.score)))

async function load() {
  loading.value = true
  error.value = null
  try {
    const result = await taskApi.list(1, 100)
    rows.value = result.records
  } catch (e) {
    error.value = apiErrorMessage(e, '成绩趋势加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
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
.up {
  color: var(--aies-success);
  font-weight: 600;
}
.down {
  color: var(--aies-danger);
  font-weight: 600;
}
.dim {
  color: var(--aies-ink3);
}
</style>
