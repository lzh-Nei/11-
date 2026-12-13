<template>
  <PageShell :bare="embedded">
    <PageHeader v-if="!embedded" title="任务中心" subtitle="查看本班任务、提交状态与截止时间">
      <el-button size="small" :loading="loading" @click="load">刷新</el-button>
    </PageHeader>

    <div class="filter-row">
      <TaskFilterBar
        v-model="submitFilter"
        :options="submitOptions"
        allow-deselect
        @update:model-value="reload"
      />
    </div>

    <!-- 规则推荐：本班已发布、本人未提交且临近截止的任务（无推荐时整块隐藏） -->
    <RecommendList v-if="!embedded" scene="student_home" title="推荐待办" :limit="5" />

    <AppSkeleton v-if="loading" :rows="3" :row-height="110" class="mt" />
    <ErrorState v-else-if="error" :message="error" @retry="load" />
    <EmptyState v-else-if="!tasks.length" description="暂无任务——教师发布后这里会亮起来" />
    <ScrollArea v-else max-height="calc(100vh - 320px)" padded>
      <div class="card-list">
        <TaskCard v-for="t in tasks" :key="t.id" :task="t" @open="openTask(t)">
          <template v-if="canSubmitTask(t)">
            <el-button type="primary" size="small" @click="openSubmit(t.id)">
              {{ t.mySubmissionStatus ? '再次提交 ↗' : '提交作业 ↗' }}
            </el-button>
          </template>
          <template v-else>
            <span class="task-note">{{ taskStateNote(t) }}</span>
            <el-button size="small" text type="primary" @click="openSubmissions">
              查看提交档案
            </el-button>
          </template>
        </TaskCard>
      </div>
    </ScrollArea>

    <div v-if="total > size" class="pager">
      <el-pagination
        v-model:current-page="page"
        :page-size="size"
        :total="total"
        layout="total, prev, pager, next"
        @current-change="load"
      />
    </div>
  </PageShell>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { taskApi, type TaskInfo } from '@/api/task'
import { canSubmitTask, taskStateNote } from '@/utils/taskState'
import { apiErrorMessage } from '@/utils/error'
import { openWindow } from '@/utils/window'
import { track } from '@/utils/track'
import PageShell from '@/components/ui/PageShell.vue'
import PageHeader from '@/components/ui/PageHeader.vue'
import TaskCard from '@/components/ui/TaskCard.vue'
import TaskFilterBar from '@/components/ui/TaskFilterBar.vue'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import ScrollArea from '@/components/ui/ScrollArea.vue'
import RecommendList from '@/components/ui/RecommendList.vue'

withDefaults(defineProps<{ embedded?: boolean }>(), { embedded: false })

const loading = ref(false)
const error = ref<string | null>(null)
const tasks = ref<TaskInfo[]>([])
const page = ref(1)
const size = 10
const total = ref(0)
const submitFilter = ref('')

const submitOptions = [
  { value: 'PENDING', label: '待提交' },
  { value: 'SUBMITTED', label: '已提交' }
]

function reload(): void {
  page.value = 1
  void load()
}

/** 提交作业为下钻页：新窗口打开，保持左右模块布局 */
function openSubmit(taskId: number): void {
  openWindow(`/tasks/${taskId}/submit`)
}

/** 不可提交的卡片也给出明确去向，避免点击无反应 */
function openSubmissions(): void {
  openWindow('/submissions')
}

/** 任务卡点击：计入任务浏览行为（推荐与热度信号来源；推荐位自身的曝光/点击由 RecommendList 负责） */
function openTask(task: TaskInfo): void {
  track({ eventType: 'TASK_VIEW', scene: 'student_tasks', objectType: 'task', objectId: task.id })
  if (canSubmitTask(task)) {
    openSubmit(task.id)
  } else {
    openSubmissions()
  }
}

async function load(): Promise<void> {
  loading.value = true
  error.value = null
  try {
    const submitState = (submitFilter.value || undefined) as
      | 'SUBMITTED'
      | 'PENDING'
      | undefined
    const result = await taskApi.list(page.value, size, undefined, undefined, submitState)
    tasks.value = result.records
    total.value = result.total
  } catch (e) {
    error.value = apiErrorMessage(e, '网络或服务暂时不可用，请稍后重试')
  } finally {
    loading.value = false
  }
}
onMounted(load)
</script>

<style scoped>
.filter-row {
  display: flex;
  flex-wrap: wrap;
  gap: var(--aies-gap);
  margin-bottom: var(--aies-gap);
}
.mt {
  margin-top: var(--aies-gap);
}
.task-note {
  font-size: 12.5px;
  color: var(--aies-ink3);
}
</style>
