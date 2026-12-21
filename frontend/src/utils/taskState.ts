import type { TaskInfo } from '@/api/task'

/** 是否已过截止（关闭状态或截止时间已到） */
function isTaskOverdue(task: TaskInfo): boolean {
  if (task.status === 'CLOSED') return true
  return new Date(task.deadline).getTime() <= Date.now()
}

/** 是否可继续提交（已发布且未截止） */
export function canSubmitTask(task: TaskInfo): boolean {
  return !task.mySubmissionStatus && (task.myResubmitAllowed === true || (task.status === 'PUBLISHED' && !isTaskOverdue(task)))
}

/** 不可提交时的说明文案 */
export function taskStateNote(task: TaskInfo): string {
  if (task.mySubmissionStatus) return '已提交 · 如需重交请申请打回'
  if (task.status === 'DRAFT') return '教师尚未发布'
  if (isTaskOverdue(task)) return '任务已截止'
  return '暂不可提交'
}

/** 我的提交徽标文案（无提交返回 null） */
export function taskSubmitLabel(task: TaskInfo): string | null {
  if (task.mySubmissionStatus === 'EVALUATED') return '已评价'
  if (task.mySubmissionStatus === 'SUBMITTED') {
    return '已提交'
  }
  return null
}
