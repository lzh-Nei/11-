import { submissionApi } from './submission'
import { taskApi } from './task'

/** 提交版本和我的评价页面使用同一套完整记录与任务名称。 */
export async function loadStudentHistory() {
  const [submissions, tasks] = await Promise.all([submissionApi.mineAll(), taskApi.listAll()])
  return {
    submissions,
    taskNames: Object.fromEntries(tasks.map(task => [task.id, task.title]))
  }
}
