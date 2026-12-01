<template>
  <!-- 任务完成情况（学生）：按任务汇总本人的提交与出分状态 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>任务完成情况</h3>
        <p>按任务查看本人的提交与出分状态，及时发现待提交与已逾期任务</p>
      </div>
      <div class="actions">
        <el-select v-model="filter" size="small" style="width: 128px">
          <el-option v-for="item in FILTERS" :key="item" :label="item" :value="item" />
        </el-select>
        <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
      </div>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!rows.length"
      description="还没有已发布任务——教师发布后会出现在这里"
      action-text="去任务中心"
      @action="router.push('/tasks')"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="任务总数" :value="rows.length" />
        <StatCard label="待提交" :value="counts['待提交']" footnote="仍在截止时间内" />
        <StatCard label="已提交" :value="counts['已提交']" footnote="等待评分" />
        <StatCard label="已出分" :value="counts['已出分']" />
        <StatCard label="已逾期" :value="counts['已逾期']" />
      </div>

      <ChartPanel title="任务状态构成" hint="全部已发布任务">
        <div class="bar-list">
          <div v-for="item in statusBars" :key="item.label" class="bar-row">
            <span class="bar-label">{{ item.label }}</span>
            <div class="bar-track">
              <i :style="{ width: barWidth(item.count, rows.length) }"></i>
            </div>
            <b class="bar-count">{{ item.count }}</b>
          </div>
        </div>
      </ChartPanel>

      <ChartPanel title="任务清单" :hint="`当前筛选：${filter}`">
        <el-table :data="filteredRows" stripe size="small">
          <el-table-column prop="title" label="任务" min-width="190" />
          <el-table-column label="班级" width="130">
            <template #default="{ row }">{{ row.className ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="截止时间" width="160">
            <template #default="{ row }">{{ formatDateTime(row.deadline) }}</template>
          </el-table-column>
          <el-table-column label="我的状态" width="100">
            <template #default="{ row }">
              <el-tag :type="tagType(statusOf(row))" size="small">{{ statusOf(row) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="我的分数" width="90">
            <template #default="{ row }">
              <b v-if="row.myTotalScore != null">{{ row.myTotalScore }}</b>
              <span v-else class="dim">—</span>
            </template>
          </el-table-column>
          <el-table-column label="评分指标" width="90">
            <template #default="{ row }">{{ row.metrics.length }} 项</template>
          </el-table-column>
          <el-table-column label="操作" width="100">
            <template #default>
              <el-button size="small" text type="primary" @click="router.push('/submissions')">
                提交档案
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
import { formatDateTime } from '@/utils/format'
import { barWidth } from '@/utils/reportStats'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'

type UiStatus = '待提交' | '已提交' | '已出分' | '已逾期'
const FILTERS = ['全部', ...(['待提交', '已提交', '已出分', '已逾期'] as UiStatus[])]

const router = useRouter()
const loading = ref(false)
const error = ref<string | null>(null)
const rows = ref<TaskInfo[]>([])
const filter = ref<string>('全部')

function statusOf(task: TaskInfo): UiStatus {
  if (task.mySubmissionStatus === 'EVALUATED') return '已出分'
  if (task.mySubmissionStatus === 'SUBMITTED') return '已提交'
  if (task.deadline && new Date(task.deadline).getTime() < Date.now()) return '已逾期'
  return '待提交'
}

const counts = computed<Record<UiStatus, number>>(() => {
  const result: Record<UiStatus, number> = { 待提交: 0, 已提交: 0, 已出分: 0, 已逾期: 0 }
  rows.value.forEach((task) => {
    result[statusOf(task)] += 1
  })
  return result
})
const statusBars = computed(() =>
  (Object.keys(counts.value) as UiStatus[]).map((label) => ({ label, count: counts.value[label] }))
)
const filteredRows = computed(() =>
  filter.value === '全部' ? rows.value : rows.value.filter((task) => statusOf(task) === filter.value)
)

function tagType(status: UiStatus): 'success' | 'warning' | 'danger' | 'info' {
  if (status === '已出分') return 'success'
  if (status === '已提交') return 'warning'
  if (status === '已逾期') return 'danger'
  return 'info'
}

async function load() {
  loading.value = true
  error.value = null
  try {
    const result = await taskApi.list(1, 100)
    rows.value = result.records
  } catch (e) {
    error.value = apiErrorMessage(e, '任务数据加载失败，请稍后重试')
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
.actions {
  display: flex;
  gap: 8px;
  align-items: center;
}
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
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
  grid-template-columns: 80px 1fr 40px;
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
.dim {
  color: var(--aies-ink3);
}
</style>
