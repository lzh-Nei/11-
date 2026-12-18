/* ══════════ 权限点中文映射（WP8-B1 格式化铁律：禁裸英文权限点）
   真身来源：V1__baseline.sql sys_permission 全量 26 项（perm_name 直取）
   + V4/V14 增补项（report:view:teacher / report:refresh）。
   未知权限点兜底原值灰标签，不臆造中文。 */

export const PERM_MAP: Record<string, string> = {
  'auth:logout': '退出登录',
  'user:me': '查看本人信息',
  'user:manage': '用户管理',
  'task:create': '创建任务',
  'task:publish': '发布任务',
  'task:edit': '编辑任务',
  'task:view': '查看任务',
  'submission:upload': '上传提交',
  'submission:view': '查看提交',
  'evaluation:view': '查看评价',
  'evaluation:review': '复核评价',
  'evaluation:re-evaluate': '触发重评',
  'evaluation:history:view': '查看评价历史',
  'report:view': '查看报表',
  'report:view:student': '查看本人报表',
  'report:export': '导出报表',
  'chat:use': '在线聊天',
  'report:refresh': '刷新报表缓存',
  'report:view:teacher': '教师聚合报表',
  'role:manage': '角色管理',
  'system:config': '系统参数配置',
  'class:manage': '班级管理',
  'audit:view': '审计日志查询',
  'llm:config': 'AI 模型参数配置',
  'prompt:manage': '评分提示词管理',
  'golden:manage': '基准样本管理'
}

/** 命名空间中文名（权限卡分组用） */
export const NS_MAP: Record<string, string> = {
  auth: '认证',
  user: '用户',
  task: '任务',
  submission: '提交',
  evaluation: '评价',
  report: '报表',
  chat: '聊天',
  class: '班级',
  role: '角色',
  system: '系统',
  audit: '审计',
  llm: 'AI 模型',
  prompt: '提示词',
  golden: '基准样本'
}

export function permLabel(code: string): string {
  return PERM_MAP[code] ?? code
}

export function nsLabel(ns: string): string {
  return NS_MAP[ns] ?? ns
}

/* ══════════ 权限点 → 功能入口映射（WP8-B4 权限即导航）
   kind: route=直达路由 / action=执行动作 */
export type RoleCode = 'STUDENT' | 'TEACHER' | 'ADMIN'

type PermEntry =
  | {
      kind: 'route'
      to: string
      /** 同一权限在不同角色下的入口不同（如任务中心 vs 教学任务列表） */
      toByRole?: Partial<Record<RoleCode, string>>
      /** 该角色不开放此能力时的提示文案（不跳转） */
      denyByRole?: Partial<Record<RoleCode, string>>
      hint: string
    }
  | { kind: 'action'; act: 'logout' | 'profile'; hint: string }

export const PERM_ROUTE: Record<string, PermEntry> = {
  'auth:logout': { kind: 'action', act: 'logout', hint: '退出登录' },
  'user:me': { kind: 'action', act: 'profile', hint: '定位到个人信息卡' },
  'task:create': {
    kind: 'route',
    to: '/modules?group=teaching&child=task-list',
    toByRole: { STUDENT: '/modules?group=study&child=tasks' },
    hint: '任务列表 → 新建任务（保存为草稿）'
  },
  'task:publish': {
    kind: 'route',
    to: '/modules?group=teaching&child=task-drafts',
    toByRole: {
      STUDENT: '/modules?group=study&child=tasks',
      ADMIN: '/modules?group=teaching&child=task-list'
    },
    hint: '草稿箱 → 发布任务'
  },
  'task:edit': {
    kind: 'route',
    to: '/modules?group=teaching&child=task-list',
    toByRole: { STUDENT: '/modules?group=study&child=tasks' },
    hint: '任务列表 → 任务卡编辑'
  },
  'task:view': {
    kind: 'route',
    to: '/modules?group=teaching&child=task-list',
    toByRole: { STUDENT: '/modules?group=study&child=tasks' },
    hint: '查看任务'
  },
  'submission:upload': {
    kind: 'route',
    to: '/modules?group=teaching&child=task-list',
    toByRole: { STUDENT: '/modules?group=study&child=tasks' },
    hint: '在任务中心选择任务提交作业'
  },
  'submission:view': {
    kind: 'route',
    to: '/modules?group=teaching&child=review',
    toByRole: {
      STUDENT: '/modules?group=study&child=submissions',
      ADMIN: '/modules?group=teaching&child=evaluations'
    },
    hint: '进入提交模块（学生提交档案 / 教师评价复核）'
  },
  'evaluation:view': {
    kind: 'route',
    to: '/modules?group=teaching&child=review',
    toByRole: {
      STUDENT: '/modules?group=study&child=submissions',
      ADMIN: '/modules?group=teaching&child=evaluations'
    },
    hint: '在提交档案中点击「查看评价」查看老师或大模型评价'
  },
  'evaluation:review': {
    kind: 'route',
    to: '/modules?group=teaching&child=review',
    toByRole: { ADMIN: '/modules?group=teaching&child=evaluations' },
    hint: '进入评价复核模块'
  },
  'evaluation:re-evaluate': {
    kind: 'route',
    to: '/modules?group=teaching&child=review',
    toByRole: { ADMIN: '/modules?group=teaching&child=evaluations' },
    hint: '在评价复核工作台内操作重评'
  },
  'evaluation:history:view': {
    kind: 'route',
    to: '/modules?group=teaching&child=review',
    toByRole: { ADMIN: '/modules?group=teaching&child=evaluations' },
    hint: '版本链在评价复核工作台内查看'
  },
  'report:view': {
    kind: 'route',
    to: '/modules',
    toByRole: {
      STUDENT: '/modules?group=analysis&child=score-overview',
      TEACHER: '/modules?group=analysis&child=teaching-outcomes'
    },
    denyByRole: { ADMIN: '管理员暂不开放全局报表' },
    hint: '进入功能模块 → 学习分析 / 教学分析'
  },
  'report:view:student': {
    kind: 'route',
    to: '/modules?group=analysis&child=score-overview',
    toByRole: {
      STUDENT: '/modules?group=analysis&child=score-overview',
      TEACHER: '/modules?group=analysis&child=teaching-outcomes'
    },
    denyByRole: { ADMIN: '管理员暂不开放全局报表' },
    hint: '进入功能模块 → 学习分析 → 学习成绩看板'
  },
  'report:view:teacher': {
    kind: 'route',
    to: '/modules?group=analysis&child=teaching-outcomes',
    toByRole: {
      STUDENT: '/modules?group=analysis&child=score-overview',
      TEACHER: '/modules?group=analysis&child=teaching-outcomes'
    },
    denyByRole: { ADMIN: '管理员暂不开放全局报表' },
    hint: '进入功能模块 → 教学分析 → 教学成果看板'
  },
  'report:refresh': {
    kind: 'route',
    to: '/modules',
    toByRole: {
      STUDENT: '/modules?group=analysis&child=score-overview',
      TEACHER: '/modules?group=analysis&child=teaching-outcomes'
    },
    denyByRole: { ADMIN: '管理员暂不开放全局报表' },
    hint: '分析面板内刷新数据'
  },
  'report:export': {
    kind: 'route',
    to: '/modules?group=analysis&child=teaching-outcomes',
    toByRole: {
      STUDENT: '/modules?group=analysis&child=score-overview',
      TEACHER: '/modules?group=analysis&child=teaching-outcomes'
    },
    denyByRole: { ADMIN: '管理员暂不开放全局报表' },
    hint: '成绩看板 → 导出 Excel、PDF 或 CSV'
  },
  'chat:use': {
    kind: 'route',
    to: '/messages',
    hint: '在线私聊和班级群聊'
  },
  'user:manage': { kind: 'route', to: '/modules?group=access&child=users', hint: '进入功能模块 → 用户管理' },
  'role:manage': { kind: 'route', to: '/modules?group=access&child=roles', hint: '进入功能模块 → 角色权限' },
  'class:manage': {
    kind: 'route',
    to: '/modules?group=data&child=classes',
    denyByRole: {
      STUDENT: '班级管理为管理端能力，当前角色未开放独立入口',
      TEACHER: '班级管理为管理端能力，当前角色未开放独立入口'
    },
    hint: '进入功能模块 → 班级管理'
  },
  'audit:view': { kind: 'route', to: '/modules?group=ops&child=audit', hint: '进入功能模块 → 审计日志' },
  'llm:config': { kind: 'route', to: '/modules?group=ai&child=llm', hint: '进入功能模块 → LLM 参数' },
  'prompt:manage': {
    kind: 'route',
    to: '/modules?group=ai&child=prompts',
    hint: '进入功能模块 → 评分提示词'
  },
  'golden:manage': {
    kind: 'route',
    to: '/modules?group=data&child=golden',
    hint: '进入功能模块 → 基准样本'
  },
  'system:config': { kind: 'route', to: '/modules?group=ops&child=config', hint: '进入功能模块 → 系统配置' }
}

export function permEntry(code: string): PermEntry | null {
  return PERM_ROUTE[code] ?? (code.startsWith('report:') ? PERM_ROUTE['report:view'] : null)
}
