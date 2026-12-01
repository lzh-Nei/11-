<template>
  <!-- 评分标准质量检查：检查任务指标数量、权重合计与异常配置 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>评分标准质量检查</h3>
        <p>检查本人任务的指标数量、权重合计与零权重/重名等问题，发布前及时修正</p>
      </div>
      <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!rows.length"
      description="还没有任务——新建任务并配置评分指标后可在此检查"
      action-text="去任务列表"
      @action="router.push('/modules?group=teaching&child=task-list')"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="检查任务" :value="rows.length" unit="个" />
        <StatCard label="配置正常" :value="normalCount" unit="个" />
        <StatCard label="存在异常" :value="rows.length - normalCount" unit="个" />
        <StatCard label="平均指标数" :value="avgMetrics" unit="项" />
      </div>

      <ChartPanel title="检查结果" hint="异常项需回到草稿箱或任务列表修正">
        <el-table :data="rows" stripe size="small">
          <el-table-column prop="title" label="任务" min-width="200" />
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag :type="row.status === 'DRAFT' ? 'info' : 'success'" size="small">
                {{ row.status === 'DRAFT' ? '草稿' : '已发布' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="指标数" width="90">
            <template #default="{ row }">{{ row.metrics.length }}</template>
          </el-table-column>
          <el-table-column label="权重合计" width="100">
            <template #default="{ row }">
              <b :class="{ down: Math.abs(weightSum(row) - 100) > 0.5 }">{{ weightSum(row) }}%</b>
            </template>
          </el-table-column>
          <el-table-column label="检查结果" min-width="240">
            <template #default="{ row }">
              <template v-if="issuesOf(row).length">
                <el-tag v-for="issue in issuesOf(row)" :key="issue" type="warning" size="small" class="mr">
                  {{ issue }}
                </el-tag>
              </template>
              <el-tag v-else type="success" size="small">通过</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="120">
            <template #default="{ row }">
              <el-button
                size="small"
                text
                type="primary"
                @click="
                  router.push(
                    row.status === 'DRAFT'
                      ? '/modules?group=teaching&child=task-drafts'
                      : '/modules?group=teaching&child=task-list'
                  )
                "
              >
                {{ row.status === 'DRAFT' ? '去草稿箱' : '去任务列表' }}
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
import { taskApi, type TaskInfo } from '@/api/task'
import { apiErrorMessage } from '@/utils/error'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'

const router = useRouter()
const loading = ref(false)
const error = ref<string | null>(null)
const rows = ref<TaskInfo[]>([])

function weightSum(task: TaskInfo): number {
  return Number(
    task.metrics.reduce((sum, metric) => sum + Number(metric.weight || 0), 0).toFixed(1)
  )
}
function issuesOf(task: TaskInfo): string[] {
  const issues: string[] = []
  const metrics = task.metrics
  if (!metrics.length) {
    issues.push('未配置指标')
    return issues
  }
  if (metrics.length < 2) issues.push('指标过少')
  const sum = weightSum(task)
  if (Math.abs(sum - 100) > 0.5) issues.push(`权重合计 ${sum}%`)
  if (metrics.some((metric) => Number(metric.weight) <= 0)) issues.push('存在零权重')
  const names = metrics.map((metric) => metric.metricName.trim())
  if (new Set(names).size !== names.length) issues.push('指标重名')
  return issues
}

const normalCount = computed(
  () => rows.value.filter((task) => issuesOf(task).length === 0).length
)
const avgMetrics = computed(() => {
  if (!rows.value.length) return '—'
  const sum = rows.value.reduce((acc, task) => acc + task.metrics.length, 0)
  return (sum / rows.value.length).toFixed(1)
})

async function load() {
  loading.value = true
  error.value = null
  try {
    const result = await taskApi.list(1, 100)
    rows.value = result.records
  } catch (e) {
    error.value = apiErrorMessage(e, '评分标准加载失败，请稍后重试')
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
.mr {
  margin-right: 6px;
  margin-bottom: 4px;
}
.down {
  color: var(--aies-danger);
}
</style>
