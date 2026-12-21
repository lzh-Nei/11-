<template>
  <div class="analysis-page">
    <header class="page-head">
      <div><h3>打回申请</h3><p>处理本人发布任务的补交申请。批准会删除旧提交、文件和相关评价。</p></div>
      <el-button :loading="loading" size="small" @click="load">刷新</el-button>
    </header>
    <AppSkeleton v-if="loading" :rows="4" />
    <ErrorState v-else-if="error" :message="error" @retry="load" />
    <el-table v-else :data="rows" stripe empty-text="暂无打回申请">
      <el-table-column prop="taskTitle" label="任务" min-width="180" />
      <el-table-column prop="studentName" label="学生" width="130" />
      <el-table-column prop="reason" label="申请原因" min-width="220" />
      <el-table-column label="状态" width="140">
        <template #default="{ row }">
          <el-tag :type="row.status === 'APPROVED' ? 'success' : row.status === 'REJECTED' ? 'danger' : 'warning'">
            {{ row.status === 'PENDING' ? '待处理' : row.status === 'APPROVED' ? row.consumedAt ? '已补交' : '已打回' : '已拒绝' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="decisionReason" label="处理意见" min-width="160" />
      <el-table-column label="申请时间" width="170">
        <template #default="{ row }">{{ formatDateTime(row.createTime) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="180" fixed="right">
        <template #default="{ row }">
          <template v-if="row.status === 'PENDING'">
            <el-button size="small" type="danger" :loading="busy === row.id" @click="decide(row, true)">批准打回</el-button>
            <el-button size="small" text :disabled="busy !== null" @click="decide(row, false)">拒绝</el-button>
          </template>
          <span v-else>已处理</span>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import { submissionApi, type SubmissionReturnInfo } from '@/api/submission'
import { apiErrorMessage } from '@/utils/error'
import { formatDateTime } from '@/utils/format'
import { toast } from '@/utils/toast'
import ErrorState from '@/components/ui/ErrorState.vue'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'

const rows = ref<SubmissionReturnInfo[]>([])
const loading = ref(false)
const error = ref<string | null>(null)
const busy = ref<number | null>(null)
async function load() {
  loading.value = true
  error.value = null
  try {
    rows.value = await submissionApi.returns()
  } catch (e) {
    error.value = apiErrorMessage(e, '打回申请加载失败')
  } finally {
    loading.value = false
  }
}
async function decide(row: SubmissionReturnInfo, approve: boolean) {
  if (busy.value !== null) return
  let reason = ''
  try {
    if (approve) {
      await ElMessageBox.confirm(
        '批准后该学生此任务的旧提交、原件、评分和相关申诉将删除，学生获得一次补交机会。确认批准？',
        '批准打回', { type: 'warning', confirmButtonText: '批准并清理', cancelButtonText: '取消' }
      )
    } else {
      const result = await ElMessageBox.prompt('请填写拒绝打回的原因', '拒绝申请', {
        inputType: 'textarea',
        inputValidator: v => Boolean(v?.trim() && v.trim().length <= 500) || '填写1至500字原因'
      })
      reason = result.value.trim()
    }
  } catch {
    return
  }
  busy.value = row.id
  try {
    if (approve) await submissionApi.approveReturn(row.id)
    else await submissionApi.rejectReturn(row.id, reason)
    toast.success(approve ? '已批准打回并登记文件清理' : '已拒绝打回申请')
    await load()
  } catch {
    // 拦截器统一提示
  } finally {
    busy.value = null
  }
}
onMounted(load)
</script>
