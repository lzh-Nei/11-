import { ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import { taskApi, type TaskCreatePayload, type TaskInfo } from '@/api/task'
import { TASK_PAGE_SIZE } from '@/constants/teaching'
import { toast } from '@/utils/toast'
import { apiErrorMessage } from '@/utils/error'

interface TaskManagementOptions {
  /** 每页条数（默认 6） */
  size?: number
  /** 固定状态筛选（草稿箱传 DRAFT；任务列表不传，由 stage 决定） */
  fixedStatus?: string
  /** 无固定状态时的初始阶段 */
  initialStage?: string
  /** 新建成功后的回调（任务列表用于跳转草稿箱） */
  afterCreate?: () => void | Promise<void>
  /** 新建成功提示文案 */
  createSuccessText?: string
}

/**
 * 任务列表/草稿箱共用：分页加载、新建、编辑、发布、删除。
 * 删除规则统一为：草稿可删；已发布任务仅在无学生提交时可删；其余不可删。
 */
export function useTaskManagement(options: TaskManagementOptions = {}) {
  const size = options.size ?? TASK_PAGE_SIZE
  const loading = ref(false)
  const saving = ref(false)
  const error = ref<string | null>(null)
  const tasks = ref<TaskInfo[]>([])
  const total = ref(0)
  const page = ref(1)
  const stage = ref(options.initialStage ?? 'all')
  const createOpen = ref(false)
  const editOpen = ref(false)
  const editingTask = ref<TaskInfo | null>(null)
  let seq = 0

  function canDelete(task: TaskInfo): boolean {
    if (task.status === 'DRAFT') return true
    return task.status === 'PUBLISHED' && Number(task.submissionCount ?? 0) === 0
  }

  async function load() {
    const current = ++seq
    loading.value = true
    error.value = null
    try {
      const result = await taskApi.list(
        page.value,
        size,
        options.fixedStatus,
        options.fixedStatus ? undefined : stage.value
      )
      if (current !== seq) return
      // 切换筛选或删除后当前页可能已越界，回退一页重新拉取，避免空白页
      if (!result.records.length && page.value > 1 && result.total > 0) {
        page.value -= 1
        return load()
      }
      tasks.value = result.records
      total.value = result.total
    } catch (e) {
      if (current !== seq) return
      error.value = apiErrorMessage(e, '任务加载失败，请稍后重试')
    } finally {
      if (current === seq) loading.value = false
    }
  }

  function reload() {
    page.value = 1
    load()
  }

  function openCreate() {
    editingTask.value = null
    createOpen.value = true
  }

  function openEdit(task: TaskInfo) {
    editingTask.value = task
    editOpen.value = true
  }

  async function create(payload: TaskCreatePayload) {
    saving.value = true
    try {
      await taskApi.create(payload)
      createOpen.value = false
      toast.success(options.createSuccessText ?? '任务已保存')
      if (options.afterCreate) await options.afterCreate()
      else await load()
    } catch {
      // 拦截器已提示
    } finally {
      saving.value = false
    }
  }

  async function saveEdit(payload: TaskCreatePayload) {
    if (!editingTask.value) return
    saving.value = true
    try {
      await taskApi.update(editingTask.value.id, payload)
      editOpen.value = false
      toast.success('任务修改已保存')
      await load()
    } catch {
      // 拦截器已提示
    } finally {
      saving.value = false
    }
  }

  async function publish(task: TaskInfo) {
    try {
      await ElMessageBox.confirm(
        `发布「${task.title}」后，学生即可看到该任务。确认发布？`,
        '发布任务',
        { type: 'warning', confirmButtonText: '确认发布', cancelButtonText: '取消' }
      )
    } catch {
      return
    }
    try {
      await taskApi.publish(task.id)
      toast.success('任务已发布')
      await load()
    } catch {
      // 拦截器已提示
    }
  }

  async function remove(task: TaskInfo) {
    const isDraft = task.status === 'DRAFT'
    try {
      await ElMessageBox.confirm(
        isDraft
          ? `确定删除草稿「${task.title}」吗？删除后任务与指标配置将无法恢复。`
          : `确定删除「${task.title}」吗？删除后任务与指标配置将无法恢复。`,
        isDraft ? '删除草稿' : '删除任务',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
      )
    } catch {
      return
    }
    try {
      await taskApi.remove(task.id)
      toast.success(isDraft ? '草稿已删除' : '任务已删除')
      if (page.value > 1 && tasks.value.length === 1) page.value -= 1
      await load()
    } catch {
      // 拦截器已提示
    }
  }

  return {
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
    publish,
    remove
  }
}
