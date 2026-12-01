<template>
  <!-- 我的评价结果（学生）：汇总已出分评价，可下钻查看指标得分与评语 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>我的评价结果</h3>
        <p>汇总本人已出分的评价记录，点击可查看各指标得分、AI 评语与教师复核意见</p>
      </div>
      <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!rows.length"
      description="还没有评价结果——提交作业并完成评分后会出现在这里"
      action-text="去任务中心"
      @action="router.push('/tasks')"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="评价数量" :value="rows.length" unit="份" />
        <StatCard label="平均得分" :value="avgScore" />
        <StatCard label="最高得分" :value="maxScore" />
        <StatCard label="最低得分" :value="minScore" />
      </div>

      <ChartPanel title="评价清单" hint="按提交时间倒序">
        <el-table :data="rows" stripe size="small">
          <el-table-column label="任务" min-width="190">
            <template #default="{ row }">{{ taskTitle(row.taskId) }}</template>
          </el-table-column>
          <el-table-column prop="fileName" label="提交文件" min-width="200" />
          <el-table-column label="版本" width="70">
            <template #default="{ row }">v{{ row.versionNo }}</template>
          </el-table-column>
          <el-table-column label="评价状态" width="105">
            <template #default="{ row }"><StatusTag :status="row.evaluationStatus" /></template>
          </el-table-column>
          <el-table-column label="得分" width="80">
            <template #default="{ row }">
              <b v-if="row.totalScore != null">{{ row.totalScore }}</b>
              <span v-else class="dim">—</span>
            </template>
          </el-table-column>
          <el-table-column label="提交时间" width="170">
            <template #default="{ row }">{{ formatDateTime(row.createTime) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="110">
            <template #default="{ row }">
              <el-button
                size="small"
                text
                type="primary"
                @click="router.push(`/evaluations/${row.evaluationId}`)"
              >
                查看评价
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </ChartPanel>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { submissionApi, type SubmissionMine } from '@/api/submission'
import { taskApi } from '@/api/task'
import { apiErrorMessage } from '@/utils/error'
import { formatDateTime } from '@/utils/format'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'
import StatusTag from '@/components/ui/StatusTag.vue'

const router = useRouter()
const loading = ref(false)
const error = ref<string | null>(null)
const rows = ref<SubmissionMine[]>([])
const taskNames = ref<Record<number, string>>({})

const scores = computed(() =>
  rows.value.filter((row) => row.totalScore != null).map((row) => Number(row.totalScore))
)
const avgScore = computed(() =>
  scores.value.length
    ? (scores.value.reduce((sum, value) => sum + value, 0) / scores.value.length).toFixed(1)
    : '—'
)
const maxScore = computed(() => (scores.value.length ? Math.max(...scores.value) : '—'))
const minScore = computed(() => (scores.value.length ? Math.min(...scores.value) : '—'))

function taskTitle(taskId: number): string {
  return taskNames.value[taskId] ?? `任务 #${taskId}`
}

async function load() {
  loading.value = true
  error.value = null
  try {
    const [submissions, tasks] = await Promise.all([
      submissionApi.mine(1, 100),
      taskApi.list(1, 100)
    ])
    taskNames.value = Object.fromEntries(tasks.records.map((task) => [task.id, task.title]))
    rows.value = submissions.records
      .filter((row) => row.evaluationId != null)
      .sort((a, b) => new Date(b.createTime).getTime() - new Date(a.createTime).getTime())
  } catch (e) {
    error.value = apiErrorMessage(e, '评价结果加载失败，请稍后重试')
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
.dim {
  color: var(--aies-ink3);
}
</style>
