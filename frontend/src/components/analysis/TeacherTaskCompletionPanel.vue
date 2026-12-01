<template>
  <!-- 任务提交完成率（教师）：按任务查看提交、出分与待批阅情况 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>任务提交完成率</h3>
        <p>按任务查看提交量与出分进度，快速识别待批阅与低完成率任务</p>
      </div>
      <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!tasks.length"
      description="暂无任务数据——发布任务并收到提交后自动统计完成率"
      action-text="去任务列表"
      @action="router.push('/modules?group=teaching&child=task-list')"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="任务总数" :value="tasks.length" />
        <StatCard label="整体出分率" :value="`${overallRate}%`" footnote="已出分 / 已提交" />
        <StatCard label="全部出分任务" :value="fullyScored" unit="个" />
        <StatCard label="待批阅任务" :value="pendingTasks" unit="个" footnote="仍有提交未出分" />
      </div>

      <ChartPanel title="各任务出分率" hint="已出分份数 / 已提交份数">
        <div class="bar-list">
          <div v-for="task in tasks" :key="task.taskId" class="bar-row">
            <span class="bar-label" :title="task.title">{{ task.title }}</span>
            <div class="bar-track">
              <i :style="{ width: `${Math.round(task.rate)}%` }"></i>
            </div>
            <b class="bar-count">{{ Math.round(task.rate) }}%</b>
          </div>
        </div>
      </ChartPanel>

      <ChartPanel title="任务明细" hint="按出分率由低到高排列">
        <el-table :data="sortedTasks" stripe size="small">
          <el-table-column prop="title" label="任务" min-width="190" />
          <el-table-column label="提交" width="80">
            <template #default="{ row }">{{ row.submitted }}</template>
          </el-table-column>
          <el-table-column label="已出分" width="90">
            <template #default="{ row }">{{ row.scored }}</template>
          </el-table-column>
          <el-table-column label="出分率" width="100">
            <template #default="{ row }">{{ Math.round(row.rate) }}%</template>
          </el-table-column>
          <el-table-column label="平均分" width="90">
            <template #default="{ row }">
              {{ row.avgScore == null ? '—' : Number(row.avgScore).toFixed(1) }}
            </template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag v-if="row.submitted === 0" type="info" size="small">暂无提交</el-tag>
              <el-tag v-else-if="row.scored < row.submitted" type="warning" size="small">
                待批阅
              </el-tag>
              <el-tag v-else type="success" size="small">已出分</el-tag>
            </template>
          </el-table-column>
        </el-table>
      </ChartPanel>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { useReportOverview } from '@/composables/useReportOverview'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'

const router = useRouter()
const { overview, loading, error, load } = useReportOverview('TEACHER')

const tasks = computed(() => overview.value?.tasks ?? [])
const sortedTasks = computed(() => [...tasks.value].sort((a, b) => a.rate - b.rate))
const overallRate = computed(() => {
  const submitted = tasks.value.reduce((sum, task) => sum + task.submitted, 0)
  const scored = tasks.value.reduce((sum, task) => sum + task.scored, 0)
  return submitted ? Math.round((scored / submitted) * 100) : 0
})
const fullyScored = computed(
  () => tasks.value.filter((task) => task.submitted > 0 && task.scored >= task.submitted).length
)
const pendingTasks = computed(
  () => tasks.value.filter((task) => task.submitted > task.scored).length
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
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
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
  grid-template-columns: 140px 1fr 46px;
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
