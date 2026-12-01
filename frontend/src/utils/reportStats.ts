import type { TaskStat } from '@/api/report'

/** 报表 KPI：由任务数组聚合（ReportOverview 无顶层标量） */
export function buildKpis(tasks: TaskStat[], isTeacher: boolean) {
  const submitted = tasks.reduce((sum, task) => sum + (Number(task.submitted) || 0), 0)
  const scored = tasks.reduce((sum, task) => sum + (Number(task.scored) || 0), 0)
  return [
    { label: isTeacher ? '任务总数' : '我的任务', value: tasks.length },
    { label: '提交总数', value: submitted },
    { label: '已出分', value: scored },
    { label: '待批阅', value: Math.max(submitted - scored, 0) }
  ]
}

/** 条形宽度（至少 4% 保证可见） */
export function barWidth(value: number, max: number): string {
  return `${Math.max(4, Math.round((Number(value) / Math.max(1, max)) * 100))}%`
}

/** 出分率文案 */
export function scoreRate(row: TaskStat): string {
  const submitted = Number(row.submitted) || 0
  if (!submitted) return '—'
  return `${Math.round(((Number(row.scored) || 0) / submitted) * 100)}%`
}
