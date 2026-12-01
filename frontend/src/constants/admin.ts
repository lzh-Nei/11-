/* 管理端展示字典（角色/权限模块中文名，禁裸英文枚举） */

/** 管理端自动刷新周期（运行日志 / 消息队列监控） */
export const ADMIN_REFRESH_MS = 5000
/** 基准样本达标线（AI 分 ≥ 该值视为可用于校准） */
export const ADMIN_GOLDEN_THRESHOLD = 0.7
/** 管理端列表默认页大小 */
export const ADMIN_PAGE_SIZE = 10
/** 日志类长列表页大小 */
export const ADMIN_PAGE_SIZE_LARGE = 20
/** 需要一次性拉全量的下拉数据（班级等）页大小与最大页数 */
export const ADMIN_FULL_PAGE_SIZE = 100
export const ADMIN_FULL_MAX_PAGES = 20

export const ROLE_LABEL: Record<string, string> = {
  STUDENT: '学生',
  TEACHER: '教师',
  ADMIN: '管理员'
}

export const PERM_MODULE_LABEL: Record<string, string> = {
  auth: '认证',
  user: '用户',
  task: '任务',
  submission: '提交',
  evaluation: '评价',
  report: '报表',
  chat: '答疑',
  system: '系统',
  mq: '消息队列'
}

export const AUDIT_MODULES = [
  'auth',
  'user',
  'task',
  'submission',
  'evaluation',
  'report',
  'chat',
  'system',
  'mq'
]

export function roleLabel(code: string | null | undefined): string {
  if (!code) return '—'
  return ROLE_LABEL[code] ?? code
}

export function permModuleLabel(code: string): string {
  return PERM_MODULE_LABEL[code] ?? code
}
