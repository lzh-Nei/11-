<template>
  <!-- 被指派申诉：学生申诉随机改派给其他教师，教师在此复核或驳回 -->
  <div class="analysis-page">
    <header class="page-head">
      <div>
        <h3>被指派申诉</h3>
        <p>学生申诉会随机改派给其他教师；请核对申诉理由后重新评分或填写驳回理由</p>
      </div>
      <div class="actions">
        <el-select v-model="filter" size="small" style="width: 130px">
          <el-option v-for="item in FILTERS" :key="item" :label="item" :value="item" />
        </el-select>
        <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
      </div>
    </header>

    <AppSkeleton v-if="loading" :rows="2" :row-height="86" />
    <ErrorState v-else-if="error" :message="error" @retry="load()" />
    <EmptyState
      v-else-if="!rows.length"
      description="暂无被指派申诉——学生发起申诉后会出现在这里"
    />
    <template v-else>
      <div class="kpi-grid">
        <StatCard label="申诉总数" :value="rows.length" unit="条" />
        <StatCard label="待处理" :value="countBy('PENDING')" unit="条" />
        <StatCard label="已重新评分" :value="countBy('RESOLVED')" unit="条" />
        <StatCard label="已驳回" :value="countBy('REJECTED')" unit="条" />
      </div>

      <ChartPanel title="申诉清单" :hint="`当前筛选：${filter}`">
        <el-table :data="filteredRows" stripe size="small">
          <el-table-column label="任务" min-width="160">
            <template #default="{ row }">{{ row.taskTitle ?? `评价 #${row.evaluationId}` }}</template>
          </el-table-column>
          <el-table-column label="学生" width="110">
            <template #default="{ row }">{{ row.studentName ?? '—' }}</template>
          </el-table-column>
          <el-table-column prop="reason" label="申诉理由" min-width="220" show-overflow-tooltip />
          <el-table-column label="状态" width="120">
            <template #default="{ row }"><StatusTag :status="row.status" /></template>
          </el-table-column>
          <el-table-column label="驳回理由" min-width="150">
            <template #default="{ row }">
              <span class="dim">{{ row.rejectReason || '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="申请时间" width="170">
            <template #default="{ row }">{{ formatDateTime(row.createTime) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="170" fixed="right">
            <template #default="{ row }">
              <template v-if="row.status === 'PENDING'">
                <el-button size="small" text type="primary" @click="openEvaluation(row)">
                  去复评
                </el-button>
                <el-button
                  size="small"
                  text
                  type="danger"
                  :loading="busyId === row.id"
                  :disabled="busyId != null"
                  @click="reject(row)"
                >
                  驳回
                </el-button>
              </template>
              <el-button
                v-else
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
import { ElMessageBox } from 'element-plus'
import { evaluationApi, type AppealVO } from '@/api/evaluation'
import { apiErrorMessage } from '@/utils/error'
import { formatDateTime } from '@/utils/format'
import { toast } from '@/utils/toast'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import StatCard from '@/components/ui/StatCard.vue'
import ChartPanel from '@/components/ui/ChartPanel.vue'
import StatusTag from '@/components/ui/StatusTag.vue'

const FILTERS = ['全部', '待处理', '已重新评分', '已驳回']
const STATUS_MAP: Record<string, AppealVO['status']> = {
  待处理: 'PENDING',
  已重新评分: 'RESOLVED',
  已驳回: 'REJECTED'
}

const router = useRouter()
const loading = ref(false)
const error = ref<string | null>(null)
const rows = ref<AppealVO[]>([])
const filter = ref('全部')
const busyId = ref<number | null>(null)

const filteredRows = computed(() => {
  const status = STATUS_MAP[filter.value]
  return status ? rows.value.filter((row) => row.status === status) : rows.value
})

function countBy(status: AppealVO['status']): number {
  return rows.value.filter((row) => row.status === status).length
}

function openEvaluation(row: AppealVO) {
  router.push(`/evaluations/${row.evaluationId}/review`)
}

async function reject(row: AppealVO) {
  let reason = ''
  try {
    const result = await ElMessageBox.prompt('请填写驳回理由（5-500 字），将通知学生', '驳回申诉', {
      confirmButtonText: '确认驳回',
      cancelButtonText: '取消',
      inputType: 'textarea',
      inputValidator: (value: string) => {
        const text = (value ?? '').trim()
        if (text.length < 5) return '理由至少 5 个字'
        if (text.length > 500) return '理由最多 500 个字'
        return true
      }
    })
    reason = String(result.value ?? '').trim()
  } catch {
    return
  }
  busyId.value = row.id
  try {
    await evaluationApi.rejectAppeal(row.id, reason)
    toast.success('申诉已驳回，已通知学生')
    await load()
  } catch (e) {
    toast.error(apiErrorMessage(e, '驳回失败，请稍后重试'))
  } finally {
    if (busyId.value === row.id) busyId.value = null
  }
}

async function load() {
  loading.value = true
  error.value = null
  try {
    const result = await evaluationApi.assignedAppeals(1, 100)
    rows.value = [...result.records].sort(
      (a, b) => new Date(b.createTime).getTime() - new Date(a.createTime).getTime()
    )
  } catch (e) {
    error.value = apiErrorMessage(e, '申诉列表加载失败，请稍后重试')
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
