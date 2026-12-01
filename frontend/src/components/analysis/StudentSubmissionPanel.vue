<template>
  <!-- 提交与评价记录（学生）：提交版本、解析状态、评价状态与得分 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>提交与评价记录</h3>
        <p>汇总本人提交版本、文件解析与评价出分情况，按评价状态快速筛选</p>
      </div>
      <div class="actions">
        <el-select v-model="filter" size="small" style="width: 120px">
          <el-option v-for="item in FILTERS" :key="item" :label="item" :value="item" />
        </el-select>
        <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
      </div>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!rows.length"
      description="还没有提交记录——去任务中心提交第一份作业"
      action-text="去任务中心"
      @action="router.push('/tasks')"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="提交总数" :value="total" unit="份" />
        <StatCard label="解析成功" :value="parseOk" unit="份" />
        <StatCard label="已出分" :value="scoredCount" unit="份" />
        <StatCard label="平均得分" :value="avgScore" :footnote="`基于 ${scoredCount} 份已出分提交`" />
      </div>

      <ChartPanel title="提交明细" :hint="`当前筛选：${filter}`">
        <el-table :data="filteredRows" stripe size="small">
          <el-table-column prop="fileName" label="文件" min-width="220" />
          <el-table-column label="版本" width="70">
            <template #default="{ row }">v{{ row.versionNo }}</template>
          </el-table-column>
          <el-table-column label="文件处理" width="105">
            <template #default="{ row }"><StatusTag :status="row.parseStatus" /></template>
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
          <el-table-column label="操作" width="100">
            <template #default>
              <el-button size="small" text type="primary" @click="router.push('/submissions')">
                查看档案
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
import { apiErrorMessage } from '@/utils/error'
import { formatDateTime } from '@/utils/format'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'
import StatusTag from '@/components/ui/StatusTag.vue'

const FILTERS = ['全部', '已出分', '处理中', '失败']
const SCORED = ['AI_DONE', 'REVIEWED']

const router = useRouter()
const loading = ref(false)
const error = ref<string | null>(null)
const rows = ref<SubmissionMine[]>([])
const total = ref(0)
const filter = ref('全部')

const parseOk = computed(
  () => rows.value.filter((row) => row.parseStatus === 'SUCCESS').length
)
const scoredCount = computed(
  () => rows.value.filter((row) => SCORED.includes(row.evaluationStatus)).length
)
const avgScore = computed(() => {
  const scores = rows.value
    .filter((row) => row.totalScore != null)
    .map((row) => Number(row.totalScore))
  if (!scores.length) return '—'
  return (scores.reduce((sum, value) => sum + value, 0) / scores.length).toFixed(1)
})
const filteredRows = computed(() => {
  if (filter.value === '已出分') {
    return rows.value.filter((row) => SCORED.includes(row.evaluationStatus))
  }
  if (filter.value === '处理中') {
    return rows.value.filter((row) => row.evaluationStatus === 'PENDING')
  }
  if (filter.value === '失败') {
    return rows.value.filter((row) => row.evaluationStatus === 'FAILED')
  }
  return rows.value
})

async function load() {
  loading.value = true
  error.value = null
  try {
    const result = await submissionApi.mine(1, 50)
    rows.value = result.records
    total.value = result.total
  } catch (e) {
    error.value = apiErrorMessage(e, '提交记录加载失败，请稍后重试')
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
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: var(--aies-gap);
}
.dim {
  color: var(--aies-ink3);
}
</style>
