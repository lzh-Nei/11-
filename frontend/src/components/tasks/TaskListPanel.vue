<template>
  <section class="panel">
    <div class="head">
      <div>
        <h3>任务列表</h3>
        <p class="hint">
          {{
            readonly
              ? '任务列表只展示全部教师的已发布和已截止任务；草稿在草稿箱中查看。'
              : '任务列表只展示已发布和已截止任务；新建任务保存后进入草稿箱，确认后再发布。'
          }}
        </p>
      </div>
      <div class="head-actions">
        <el-button v-if="!readonly" type="primary" @click="openCreate">新建任务</el-button>
        <el-button size="small" :loading="loading" @click="load">刷新</el-button>
      </div>
    </div>

    <TaskFilterBar v-model="stage" :options="stageOptions" class="filter" @update:model-value="reload" />

    <AppSkeleton v-if="loading" :rows="3" :row-height="110" />
    <ErrorState v-else-if="error" :message="error" @retry="load" />
    <EmptyState
      v-else-if="!tasks.length"
      :description="
        readonly
          ? '当前没有已发布或已截止任务'
          : '还没有已发布任务，点击“新建任务”保存草稿后再到草稿箱发布'
      "
    />
    <div v-else class="card-list">
      <TaskCard
        v-for="t in tasks"
        :key="t.id"
        :task="t"
        :clickable="!readonly && t.status === 'PUBLISHED'"
        @open="openCard(t)"
      >
        <template v-if="!readonly">
          <el-button
            v-if="t.status === 'PUBLISHED'"
            size="small"
            type="primary"
            plain
            @click="openEdit(t)"
          >
            编辑
          </el-button>
          <el-button v-if="canDelete(t)" size="small" type="danger" plain @click="remove(t)">
            删除
          </el-button>
          <span v-else-if="t.status === 'PUBLISHED'" class="lock-note">
            已有学生提交，不能删除
          </span>
          <el-button v-if="canArchive(t)" :loading="archiving === t.id" size="small" plain @click="archive(t)">
            归档
          </el-button>
          <span v-if="stage === 'archived'" class="lock-note">已归档</span>
        </template>
      </TaskCard>
    </div>

    <div v-if="total > size" class="pager">
      <el-pagination
        v-model:current-page="page"
        :page-size="size"
        :total="total"
        layout="total, prev, pager, next"
        @current-change="load"
      />
    </div>

    <TaskFormDialog
      v-model="createOpen"
      title="新建任务"
      submit-text="保存为草稿"
      :loading="saving"
      @submit="create"
    />
    <TaskFormDialog
      v-model="editOpen"
      title="编辑任务"
      :initial="editingTask"
      submit-text="保存修改"
      :loading="saving"
      :lock-structure="editLocked"
      @submit="saveEdit"
    />
  </section>
</template>

<script setup lang="ts">
import { ElMessageBox } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { taskApi } from '@/api/task'
import { ref } from 'vue'

import { computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import type { TaskInfo } from '@/api/task'
import { useTaskManagement } from '@/composables/useTaskManagement'
import TaskCard from '@/components/ui/TaskCard.vue'
import TaskFilterBar from '@/components/ui/TaskFilterBar.vue'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import TaskFormDialog from '@/components/tasks/TaskFormDialog.vue'

const auth = useAuthStore()
const archiving = ref<number | null>(null)

function canArchive(task: TaskInfo) {
  return stage.value !== 'archived' && auth.role === 'TEACHER' && auth.me?.id === task.teacherId &&
    (task.status === 'CLOSED' || (task.status === 'PUBLISHED' && stage.value === 'ended'))
}

async function archive(task: TaskInfo) {
  if (archiving.value !== null) return
  try {
    await ElMessageBox.confirm('归档后将从默认任务列表隐藏，提交、评价和申诉仍可查看。', '归档任务')
  } catch {
    return
  }
  archiving.value = task.id
  try {
    await taskApi.archive(task.id)
    await load()
  } catch {
    // 请求层显示失败原因。
  } finally {
    archiving.value = null
  }
}

const props = withDefaults(defineProps<{ readonly?: boolean }>(), { readonly: false })

const router = useRouter()
const {
  size,
  loading,
  saving,
  error,
  tasks,
  total,
  page,
  stage,
  createOpen,
  editOpen,
  editingTask,
  canDelete,
  load,
  reload,
  openCreate,
  openEdit,
  create,
  saveEdit,
  remove
} = useTaskManagement({
  afterCreate: async () => {
    await router.push('/modules?group=teaching&child=task-drafts')
  },
  createSuccessText: '任务已保存到草稿箱，可在草稿箱发布'
})

const stageOptions = [
  { value: 'all', label: '全部' },
  { value: 'published', label: '已发布' },
  { value: 'ended', label: '已截止' },
  { value: 'archived', label: '已归档' }
]

const editLocked = computed(
  () =>
    editingTask.value?.status === 'PUBLISHED' &&
    Number(editingTask.value?.submissionCount ?? 0) > 0
)

function openCard(task: TaskInfo) {
  if (props.readonly || task.status !== 'PUBLISHED') return
  openEdit(task)
}

onMounted(load)
</script>

<style scoped>
.panel {
  min-width: 0;
}
.head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 8px;
  flex-wrap: wrap;
}
.head h3 {
  margin: 0;
  font-size: 15px;
  color: var(--aies-ink);
}
.head-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
.hint {
  margin: 5px 0 10px;
  font-size: 12px;
  color: var(--aies-ink3);
  line-height: 1.7;
}
.filter {
  margin-bottom: var(--aies-gap);
}
.lock-note {
  font-size: 12.5px;
  color: var(--aies-ink3);
}
</style>
