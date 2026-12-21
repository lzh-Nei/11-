<template>
  <PageShell :width="860">
    <PageHeader
      title="提交作业"
      :subtitle="task.title ? `${task.title} · 上传并提交作业` : '上传并提交作业'"
    >
      <BackButton />
      <el-button @click="router.push('/tasks')">返回任务中心</el-button>
    </PageHeader>

    <ScrollArea max-height="calc(100vh - 220px)" padded>
      <ErrorState
        v-if="taskIdInvalid"
        title="任务编号无效"
        message="请从任务中心重新进入提交页面。"
        :retryable="false"
      />
      <AppSkeleton v-else-if="loading" :rows="2" :row-height="70" />
      <ErrorState v-else-if="error" :message="error" @retry="load" />
      <template v-else>
        <!-- 任务详情卡（S-05 真身渲染） -->
        <section class="detail-card">
          <div class="dc-head">
            <b>{{ task.title }}</b>
            <StatusTag :status="task.status" />
          </div>
          <p v-if="task.description" class="dc-desc">{{ task.description }}</p>
          <div class="dc-row">
            <span class="dc-label">截止</span>
            <DeadlineBadge :deadline="task.deadline" :status="task.status" />
          </div>
          <div class="dc-row">
            <span class="dc-label">评分指标（合计 100%）</span>
            <div class="dc-metrics">
              <span v-for="m in task.metrics" :key="m.id" class="metric-chip">
                {{ m.metricName }} <b>{{ m.weight }}%</b>
              </span>
            </div>
          </div>
        </section>

        <el-alert v-if="submitted" title="已提交，申请教师打回后才能重新提交"
          type="info" show-icon :closable="false" class="ver-tip">
          进入「提交档案」查看评价、申请打回及跟踪进度。
        </el-alert>

        <el-alert v-else-if="closed" title="任务已截止，无法提交"
          type="error" show-icon :closable="false" class="ver-tip" />

        <template v-else>
          <!-- 上传区图形交互（upload 铁律：进度/速度/取消/失败重试） -->
          <FileUploadZone
            accept=".docx,.pdf,.jpg,.jpeg,.png"
            idle-title="选择作业文件"
            :uploading="uploading"
            :committing="committing"
            :failed="failed"
            :file-name="file?.name ?? ''"
            :percent="percent"
            :sent-bytes="sentBytes"
            :total-bytes="file?.size ?? 0"
            :bytes-per-second="speed"
            @pick="pick"
            @cancel="cancelUpload"
            @retry-upload="onSubmit"
          />

          <section v-if="file || resumeHint" class="part-info" aria-live="polite">
            <strong>{{ file ? file.name : resumeHint }}</strong>
            <div v-if="file">{{ status || '确认提交后开始上传' }}</div>
            <div v-if="parts.length" class="part-list">
              <span v-for="(state, i) in parts" :key="i" :data-state="state">{{ i + 1 }} {{ state }}</span>
            </div>
            <el-button v-if="uploading && !committing && parts.length" size="small" @click="pause">暂停上传</el-button>
          </section>
          <div class="actions">
            <ConfirmAction
              title="提交作业"
              message="提交后系统会自动检查并评分。如提交错误，必须在提交档案申请教师打回后才能重新提交。确认提交？"
              confirm-text="确认提交"
              @execute="onConfirmSubmit"
            >
              <template #default="{ trigger, loading: confirming }">
                <el-button
                  type="primary"
                  :loading="confirming"
                  :disabled="!file || uploading"
                  @click="trigger"
                >
                  {{ paused || failed ? '继续上传' : '提交作业' }}
                </el-button>
              </template>
            </ConfirmAction>
            <span v-if="!file" class="dim">请先选择文件（DOCX、PDF、PNG 或 JPEG，≤ 20MB，截图 ≤ 1200 万像素）</span>
          </div>
        </template>
      </template>
    </ScrollArea>
  </PageShell>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { taskApi, type TaskInfo } from '@/api/task'
import { clearPending, pending } from '@/api/parts'
import { useFileUpload } from '@/composables/useFileUpload'
import { apiErrorMessage } from '@/utils/error'
import PageShell from '@/components/ui/PageShell.vue'
import PageHeader from '@/components/ui/PageHeader.vue'
import FileUploadZone from '@/components/ui/FileUploadZone.vue'
import BackButton from '@/components/ui/BackButton.vue'
import StatusTag from '@/components/ui/StatusTag.vue'
import DeadlineBadge from '@/components/ui/DeadlineBadge.vue'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import ConfirmAction from '@/components/ui/ConfirmAction.vue'

const route = useRoute()
const router = useRouter()
const taskId = Number(route.params.id)
const taskIdInvalid = computed(() => !Number.isInteger(taskId) || taskId <= 0)

const loading = ref(false)
const error = ref<string | null>(null)
const task = ref<TaskInfo>({
  id: 0,
  title: '',
  description: '',
  teacherId: 0,
  classId: 0,
  deadline: '',
  status: '',
  publishTime: null,
  createTime: '',
  className: null,
  teacherName: null,
  metrics: []
})
const submitted = computed(() => Boolean(task.value.mySubmissionStatus))

const resumeHint = ref('')
const { paused, committing, status, parts, pause, file, uploading, failed, percent, sentBytes, speed, pick, submit, cancel } =
  useFileUpload()

/** 已截止/已关闭：前端先行拦截，后端 40002 仍为最终兜底 */
const closed = computed(() => {
  if (task.value.myResubmitAllowed) return false
  if (!task.value.deadline) return false
  if (task.value.status === 'CLOSED') return true
  return new Date(task.value.deadline).getTime() <= Date.now()
})

async function load(): Promise<void> {
  if (taskIdInvalid.value) return
  loading.value = true
  error.value = null
  try {
    task.value = await taskApi.detail(taskId)
  } catch (e) {
    error.value = apiErrorMessage(e, '网络或服务暂时不可用，请稍后重试')
  } finally {
    loading.value = false
  }
}

function cancelUpload() {
  if (committing.value) return
  cancel()
  resumeHint.value = ''
  clearPending(taskId)
}

async function onSubmit(): Promise<void> {
  if (!file.value || closed.value || submitted.value) return
  const vo = await submit(taskId)
  if (vo) {
    task.value.mySubmissionStatus = 'SUBMITTED'
    task.value.myResubmitAllowed = false
  }
}

/** ConfirmAction 闭环：execute(done) → 真实提交 → done 收口 */
async function onConfirmSubmit(done: () => void): Promise<void> {
  await onSubmit()
  done()
}

onMounted(async () => {
  await load()
  if (!submitted.value && !closed.value && !error.value) resumeHint.value = await pending(taskId)
})
</script>

<style scoped>
.part-info { margin: 14px 0; display: grid; gap: 8px; font-size: 13px; overflow-wrap: anywhere; }
.part-list { display: flex; flex-wrap: wrap; gap: 5px; }
.part-list span { background: #eef2fa; color: #374151; padding: 4px 7px; border-radius: 5px; }
.part-list [data-state="完成"] { background: #def7ec; color: #13644c; }
.part-list [data-state="传输"] { background: #dbeafe; color: #1d4ed8; }
.part-list [data-state="补传"], .part-list [data-state="重试"] { background: #ffedd5; color: #9a3412; }
.detail-card {
  background: var(--aies-surface);
  border: 1px solid var(--aies-border);
  border-radius: var(--aies-radius-lg);
  box-shadow: var(--aies-shadow);
  padding: var(--aies-gap-lg);
}
.dc-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
  font-size: 16px;
  color: var(--aies-ink);
}
.dc-desc {
  margin: 8px 0;
  font-size: 13px;
  color: var(--aies-ink2);
}
.dc-row {
  margin-top: 10px;
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.dc-label {
  font-size: 12px;
  color: var(--aies-ink3);
  flex: none;
}
.dc-metrics,
.metric-chip {
  display: inline-flex;
}
.metric-chip {
  font-size: 12px;
  padding: 3px 10px;
  border-radius: var(--aies-radius-pill);
  background: var(--aies-paper);
  border: 1px solid var(--aies-border);
  color: var(--aies-ink2);
  margin-right: 8px;
}
.metric-chip b {
  color: var(--aies-brand);
  font-family: var(--aies-mono, monospace);
}
.ver-tip {
  margin: var(--aies-gap) 0;
}
.actions {
  margin: var(--aies-gap) 0;
  display: flex;
  align-items: center;
  gap: 12px;
}
.dim {
  font-size: 12.5px;
  color: var(--aies-ink3);
}
</style>
