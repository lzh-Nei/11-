<template>
  <!-- 申诉进度（学生）：本人评价申诉的处理状态、改派教师与结果 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>申诉进度</h3>
        <p>跟踪本人对已复核评价发起的申诉，查看受理状态、改派教师与驳回理由</p>
      </div>
      <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!rows.length"
      description="暂无申诉记录——在提交档案中对已复核评价可发起申诉"
      action-text="去提交档案"
      @action="router.push('/submissions')"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="申诉总数" :value="rows.length" unit="条" />
        <StatCard label="处理中" :value="countBy('PENDING')" unit="条" />
        <StatCard label="已重新评分" :value="countBy('RESOLVED')" unit="条" />
        <StatCard label="驳回 / 撤回" :value="countBy('REJECTED') + countBy('CANCELED')" unit="条" />
      </div>

      <ChartPanel title="申诉记录" hint="按申请时间倒序">
        <el-table :data="rows" stripe size="small">
          <el-table-column label="任务" min-width="170">
            <template #default="{ row }">{{ row.taskTitle ?? `评价 #${row.evaluationId}` }}</template>
          </el-table-column>
          <el-table-column prop="reason" label="申诉原因" min-width="220" show-overflow-tooltip />
          <el-table-column label="指派教师" width="120">
            <template #default="{ row }">{{ row.assignedTeacherName ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="状态" width="120">
            <template #default="{ row }"><StatusTag :status="row.status" /></template>
          </el-table-column>
          <el-table-column label="驳回理由" min-width="160">
            <template #default="{ row }">
              <span class="dim">{{ row.rejectReason || '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="申请时间" width="170">
            <template #default="{ row }">{{ formatDateTime(row.createTime) }}</template>
          </el-table-column>
          <el-table-column label="处理时间" width="170">
            <template #default="{ row }">
              {{ row.resolvedTime ? formatDateTime(row.resolvedTime) : '—' }}
            </template>
          </el-table-column>
        </el-table>
      </ChartPanel>
    </template>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { evaluationApi, type AppealVO } from '@/api/evaluation'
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
const rows = ref<AppealVO[]>([])

function countBy(status: AppealVO['status']): number {
  return rows.value.filter((row) => row.status === status).length
}

async function load() {
  loading.value = true
  error.value = null
  try {
    const result = await evaluationApi.myAppeals(1, 50)
    rows.value = [...result.records].sort(
      (a, b) => new Date(b.createTime).getTime() - new Date(a.createTime).getTime()
    )
  } catch (e) {
    error.value = apiErrorMessage(e, '申诉进度加载失败，请稍后重试')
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
