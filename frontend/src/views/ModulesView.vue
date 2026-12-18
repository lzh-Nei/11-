<template>
  <!-- 功能模块（三角色统一）：顶部横向二级模块 + 紧邻顶部栏的纵向三级目录 + 内容展示区。
       权限清单统一收口在「账号与权限 → 权限清单」；内容区弹性填满，避免底部大块留白。 -->
  <PageShell fill fluid>
    <PageHeader
      title="功能模块"
      :subtitle="`${roleTitle} · 集中管理教学、数据与账号功能`"
    />

    <div class="browser">
      <nav class="l2-bar" aria-label="二级模块">
        <button
          v-for="g in groups"
          :key="g.key"
          type="button"
          class="l2-item"
          :class="{ active: g.key === activeGroupKey }"
          @click="selectGroup(g)"
        >
          <NavIcon :name="g.icon" />
          <span>{{ g.label }}</span>
        </button>
        <div class="l2-user">
          <UserBadge />
        </div>
      </nav>

      <div class="browser-body" :class="{ 'no-l3': !hasChildren }">
        <aside v-if="hasChildren" class="l3-nav" aria-label="三级目录">
          <p class="l3-title">{{ selectedGroup?.label }}</p>
          <button
            v-for="c in primaryChildren"
            :key="c.key"
            type="button"
            class="l3-item"
            :class="{ active: c.key === activeChildKey }"
            @click="selectChild(c)"
          >
            <NavIcon :name="c.icon" />
            <span>{{ c.label }}</span>
          </button>
          <label v-if="additionalChildren.length" class="additional-views">
            <span>更多视图</span>
            <select :value="activeChildKey" aria-label="更多视图" @change="selectAdditional">
              <option value="" disabled>选择视图</option>
              <option v-for="child in additionalChildren" :key="child.key" :value="child.key">
                {{ child.label }}
              </option>
            </select>
          </label>
        </aside>

        <section class="content">
          <ScrollArea fill>
            <component :is="pageComponent" v-if="pageComponent" v-bind="pageProps ?? {}" />
            <div v-else class="placeholder">请选择左侧三级目录</div>
          </ScrollArea>
        </section>
      </div>
    </div>
  </PageShell>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, defineComponent, h, ref, watch, type Component } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { roleLabel } from '@/constants/admin'
import PageShell from '@/components/ui/PageShell.vue'
import PageHeader from '@/components/ui/PageHeader.vue'
import ScrollArea from '@/components/ui/ScrollArea.vue'
import NavIcon from '@/components/ui/NavIcon.vue'
import UserBadge from '@/components/layout/UserBadge.vue'

import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'

const PanelError = defineComponent({
  setup: () => () => h(ErrorState, {
    message: '功能模块加载失败，请刷新页面重试',
    onRetry: () => window.location.reload()
  })
})

function lazyPanel(loader: () => Promise<{ default: Component }>) {
  return defineAsyncComponent({ loader, loadingComponent: AppSkeleton, errorComponent: PanelError })
}

const PermissionCatalog = lazyPanel(() => import('@/components/business/PermissionCatalog.vue'))
const AnalysisOverviewPanel = lazyPanel(() => import('@/components/analysis/AnalysisOverviewPanel.vue'))
const ScoreDistributionPanel = lazyPanel(() => import('@/components/analysis/ScoreDistributionPanel.vue'))
const MetricProfilePanel = lazyPanel(() => import('@/components/analysis/MetricProfilePanel.vue'))
const ScoreConsistencyPanel = lazyPanel(() => import('@/components/analysis/ScoreConsistencyPanel.vue'))
const StudentTaskProgressPanel = lazyPanel(() => import('@/components/analysis/StudentTaskProgressPanel.vue'))
const StudentSubmissionPanel = lazyPanel(() => import('@/components/analysis/StudentSubmissionPanel.vue'))
const StudentScoreTrendPanel = lazyPanel(() => import('@/components/analysis/StudentScoreTrendPanel.vue'))
const TeacherTaskCompletionPanel = lazyPanel(() => import('@/components/analysis/TeacherTaskCompletionPanel.vue'))
const TeacherReviewWorkloadPanel = lazyPanel(() => import('@/components/analysis/TeacherReviewWorkloadPanel.vue'))
const TeacherStudentRankingPanel = lazyPanel(() => import('@/components/analysis/TeacherStudentRankingPanel.vue'))
const TodoTasksPanel = lazyPanel(() => import('@/components/student/TodoTasksPanel.vue'))
const RubricPanel = lazyPanel(() => import('@/components/student/RubricPanel.vue'))
const MyEvaluationsPanel = lazyPanel(() => import('@/components/student/MyEvaluationsPanel.vue'))
const AppealProgressPanel = lazyPanel(() => import('@/components/student/AppealProgressPanel.vue'))
const SubmissionVersionsPanel = lazyPanel(() => import('@/components/student/SubmissionVersionsPanel.vue'))
const TeacherTodoPanel = lazyPanel(() => import('@/components/teaching/TeacherTodoPanel.vue'))
const AssignedAppealsPanel = lazyPanel(() => import('@/components/teaching/AssignedAppealsPanel.vue'))
const TaskDeadlinePanel = lazyPanel(() => import('@/components/teaching/TaskDeadlinePanel.vue'))
const RubricQualityPanel = lazyPanel(() => import('@/components/teaching/RubricQualityPanel.vue'))
const EvaluationSearchPanel = lazyPanel(() => import('@/components/teaching/EvaluationSearchPanel.vue'))
const StudentTasks = lazyPanel(() => import('@/views/StudentTasks.vue'))
const StudentSubmissions = lazyPanel(() => import('@/views/StudentSubmissions.vue'))
const TaskListPanel = lazyPanel(() => import('@/components/tasks/TaskListPanel.vue'))
const TaskDraftsPanel = lazyPanel(() => import('@/components/tasks/TaskDraftsPanel.vue'))
const TeacherWorkflowPanel = lazyPanel(() => import('@/components/business/TeacherWorkflowPanel.vue'))
const AdminEvaluationsView = lazyPanel(() => import('@/components/admin/AdminEvaluationsView.vue'))
const UsersPanel = lazyPanel(() => import('@/components/admin/UsersPanel.vue'))
const RolesPanel = lazyPanel(() => import('@/components/admin/RolesPanel.vue'))
const ClassesPanel = lazyPanel(() => import('@/components/admin/ClassesPanel.vue'))
const LogCenterPanel = lazyPanel(() => import('@/components/admin/LogCenterPanel.vue'))
const LlmConfigPanel = lazyPanel(() => import('@/components/admin/LlmConfigPanel.vue'))
const PromptPanel = lazyPanel(() => import('@/components/admin/PromptPanel.vue'))
const GoldenPanel = lazyPanel(() => import('@/components/admin/GoldenPanel.vue'))
const ConfigPanel = lazyPanel(() => import('@/components/admin/ConfigPanel.vue'))
const MqMonitorPanel = lazyPanel(() => import('@/components/admin/MqMonitorPanel.vue'))

interface ModuleChild {
  key: string
  label: string
  icon: string
  component: Component
  props?: Record<string, unknown>
}
interface ModuleGroup {
  key: string
  label: string
  icon: string
  children: ModuleChild[]
}

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

const permCatalog: ModuleChild = {
  key: 'perms',
  label: '权限清单',
  icon: 'lock',
  component: PermissionCatalog
}

const studentGroups: ModuleGroup[] = [
  {
    key: 'study',
    label: '学习任务',
    icon: 'tasks',
    children: [
      { key: 'tasks', label: '任务中心', icon: 'tasks', component: StudentTasks, props: { embedded: true } },
      {
        key: 'todo-tasks',
        label: '待办任务',
        icon: 'tasks',
        component: TodoTasksPanel
      },
      {
        key: 'rubric',
        label: '评分标准速查',
        icon: 'evaluation',
        component: RubricPanel
      },
      {
        key: 'submissions',
        label: '提交档案',
        icon: 'archive',
        component: StudentSubmissions,
        props: { embedded: true }
      },
      {
        key: 'submission-versions',
        label: '提交版本记录',
        icon: 'archive',
        component: SubmissionVersionsPanel
      },
      {
        key: 'my-evaluations',
        label: '我的评价结果',
        icon: 'review',
        component: MyEvaluationsPanel
      },
      {
        key: 'appeal-progress',
        label: '申诉进度',
        icon: 'chat',
        component: AppealProgressPanel
      }
    ]
  },
  {
    key: 'analysis',
    label: '学习分析',
    icon: 'chart',
    children: [
      {
        key: 'score-overview',
        label: '学习成绩看板',
        icon: 'dashboard',
        component: AnalysisOverviewPanel,
        props: { role: 'STUDENT' }
      },
      {
        key: 'task-progress',
        label: '任务完成情况',
        icon: 'tasks',
        component: StudentTaskProgressPanel
      },
      {
        key: 'score-distribution',
        label: '成绩区间分布',
        icon: 'chart',
        component: ScoreDistributionPanel,
        props: { role: 'STUDENT' }
      },
      {
        key: 'metric-profile',
        label: '能力指标画像',
        icon: 'evaluation',
        component: MetricProfilePanel,
        props: { role: 'STUDENT' }
      },
      {
        key: 'submission-records',
        label: '提交与评价记录',
        icon: 'archive',
        component: StudentSubmissionPanel
      },
      {
        key: 'score-trend',
        label: '成绩变化趋势',
        icon: 'chart',
        component: StudentScoreTrendPanel
      }
    ]
  },
  { key: 'access', label: '账号与权限', icon: 'lock', children: [permCatalog] }
]

const teacherGroups: ModuleGroup[] = [
  {
    key: 'teaching',
    label: '教学任务',
    icon: 'manage',
    children: [
      { key: 'task-list', label: '任务列表', icon: 'tasks', component: TaskListPanel },
      { key: 'task-drafts', label: '草稿箱', icon: 'archive', component: TaskDraftsPanel },
      {
        key: 'teaching-todo',
        label: '教学待办工作台',
        icon: 'dashboard',
        component: TeacherTodoPanel
      },
      {
        key: 'task-deadline',
        label: '截止任务看板',
        icon: 'chart',
        component: TaskDeadlinePanel
      },
      {
        key: 'review',
        label: '评价与复核',
        icon: 'review',
        component: TeacherWorkflowPanel,
        props: { embedded: true }
      },
      {
        key: 'appeal-assigned',
        label: '被指派申诉',
        icon: 'review',
        component: AssignedAppealsPanel
      },
      {
        key: 'evaluation-search',
        label: '评价记录检索',
        icon: 'archive',
        component: EvaluationSearchPanel
      },
      {
        key: 'rubric-check',
        label: '评分标准质量检查',
        icon: 'evaluation',
        component: RubricQualityPanel
      }
    ]
  },
  {
    key: 'analysis',
    label: '教学分析',
    icon: 'chart',
    children: [
      {
        key: 'teaching-outcomes',
        label: '教学成果看板',
        icon: 'dashboard',
        component: AnalysisOverviewPanel,
        props: { role: 'TEACHER' }
      },
      {
        key: 'task-completion',
        label: '任务提交完成率',
        icon: 'tasks',
        component: TeacherTaskCompletionPanel
      },
      {
        key: 'score-distribution',
        label: '成绩区间分布',
        icon: 'chart',
        component: ScoreDistributionPanel,
        props: { role: 'TEACHER' }
      },
      {
        key: 'metric-profile',
        label: '能力指标画像',
        icon: 'evaluation',
        component: MetricProfilePanel,
        props: { role: 'TEACHER' }
      },
      {
        key: 'score-consistency',
        label: '评分一致性分析',
        icon: 'review',
        component: ScoreConsistencyPanel
      },
      {
        key: 'review-workload',
        label: '复核工作量',
        icon: 'archive',
        component: TeacherReviewWorkloadPanel
      },
      {
        key: 'student-ranking',
        label: '学生成绩排名',
        icon: 'user',
        component: TeacherStudentRankingPanel
      }
    ]
  },
  { key: 'access', label: '账号与权限', icon: 'lock', children: [permCatalog] }
]

const adminGroups: ModuleGroup[] = [
  {
    key: 'access',
    label: '用户与权限',
    icon: 'user',
    children: [
      { key: 'users', label: '用户管理', icon: 'user', component: UsersPanel },
      { key: 'roles', label: '角色权限', icon: 'review', component: RolesPanel },
      permCatalog
    ]
  },
  {
    key: 'teaching',
    label: '教学管理',
    icon: 'manage',
    children: [
      {
        key: 'task-list',
        label: '任务列表',
        icon: 'tasks',
        component: TaskListPanel,
        props: { readonly: true }
      },
      {
        key: 'task-drafts',
        label: '草稿箱',
        icon: 'archive',
        component: TaskDraftsPanel,
        props: { readonly: true }
      },
      { key: 'evaluations', label: '评价与复核', icon: 'review', component: AdminEvaluationsView }
    ]
  },
  {
    key: 'data',
    label: '数据与资产',
    icon: 'archive',
    children: [
      { key: 'classes', label: '班级管理', icon: 'tasks', component: ClassesPanel },
      { key: 'golden', label: '基准样本', icon: 'evaluation', component: GoldenPanel }
    ]
  },
  {
    key: 'ai',
    label: 'AI 配置',
    icon: 'chart',
    children: [
      { key: 'llm', label: '模型参数', icon: 'chart', component: LlmConfigPanel },
      { key: 'prompts', label: '评分提示词', icon: 'manage', component: PromptPanel }
    ]
  },
  {
    key: 'ops',
    label: '系统运维',
    icon: 'system',
    children: [
      { key: 'audit', label: '日志与审计', icon: 'archive', component: LogCenterPanel },
      { key: 'mq', label: '消息队列', icon: 'chart', component: MqMonitorPanel },
      { key: 'config', label: '系统配置', icon: 'system', component: ConfigPanel }
    ]
  }
]

/** 管理员三级菜单 → 所需权限；未列出的（权限清单）对所有登录角色开放 */
const ADMIN_CHILD_PERMISSIONS: Record<string, string> = {
  users: 'user:manage',
  roles: 'role:manage',
  'task-list': 'task:view',
  'task-drafts': 'task:view',
  evaluations: 'evaluation:view',
  classes: 'class:manage',
  golden: 'golden:manage',
  llm: 'llm:config',
  prompts: 'prompt:manage',
  audit: 'audit:view',
  mq: 'system:config',
  config: 'system:config'
}

/** 仅保留当前账号有权限访问的三级入口，避免展示点击后 403 的死入口 */
function filterAdminGroups(list: ModuleGroup[]): ModuleGroup[] {
  const perms = new Set(auth.me?.permissions ?? [])
  return list
    .map((g) => ({
      ...g,
      children: g.children.filter((c) => {
        const required = ADMIN_CHILD_PERMISSIONS[c.key]
        return !required || perms.has(required)
      })
    }))
    .filter(g => g.children.length > 0)
}

const groups = computed<ModuleGroup[]>(() => {
  if (auth.role === 'STUDENT') return studentGroups
  if (auth.role === 'TEACHER') return teacherGroups
  if (auth.role === 'ADMIN') return filterAdminGroups(adminGroups)
  return []
})

const roleTitle = computed(() => roleLabel(auth.role))

const activeGroupKey = ref('')
const activeChildKey = ref('')
const primaryChildren = computed(() => {
  const group = selectedGroup.value
  const children = group?.children ?? []
  if (auth.role !== 'STUDENT') return children
  if (group?.key === 'study') {
    return children.filter(child => ['tasks', 'submissions', 'my-evaluations', 'appeal-progress'].includes(child.key))
  }
  if (group?.key === 'analysis') {
    return children.filter(child => ['score-overview', 'task-progress', 'score-trend'].includes(child.key))
  }
  return children
})
const additionalChildren = computed(() =>
  (selectedGroup.value?.children ?? []).filter(child => !primaryChildren.value.includes(child))
)
function selectAdditional(event: Event) {
  const key = (event.target as HTMLSelectElement).value
  const child = additionalChildren.value.find(item => item.key === key)
  if (child) selectChild(child)
}

function resolveGroup(key: string): ModuleGroup | undefined {
  const list = groups.value
  return list.find((g) => g.key === key) ?? list[0]
}

function resolveChild(group: ModuleGroup, key: string): ModuleChild | null {
  return group.children.find((c) => c.key === key) ?? group.children[0]
}

/* 支持权限清单/外部链接带 query 直达：/modules?group=study&child=tasks */
function syncFromQuery() {
  const group = resolveGroup(String(route.query.group ?? ''))
  if (!group) {
    activeGroupKey.value = ''
    activeChildKey.value = ''
    return
  }
  const key = String(route.query.child ?? '')
  // 兼容历史报表链接，各角色跳转到自己的看板。
  const child = resolveChild(group, group.key === 'analysis' && key === 'report'
    ? (auth.role === 'TEACHER' ? 'teaching-outcomes' : 'score-overview')
    : key)
  activeGroupKey.value = group.key
  activeChildKey.value = child?.key ?? ''
}

syncFromQuery()
watch(groups, syncFromQuery)
watch(
  () => [route.query.group, route.query.child],
  () => {
    if (route.query.group || route.query.child) syncFromQuery()
  }
)

const selectedGroup = computed(() => groups.value.find((g) => g.key === activeGroupKey.value) ?? null)
const selectedChild = computed(
  () => selectedGroup.value?.children?.find((c) => c.key === activeChildKey.value) ?? null
)
const hasChildren = computed(() => (selectedGroup.value?.children?.length ?? 0) > 0)
const pageComponent = computed(() => selectedChild.value?.component ?? null)
const pageProps = computed(() => selectedChild.value?.props ?? null)

function writeQuery(groupKey: string, childKey: string) {
  // 保留其他查询参数（如来源标记），仅覆盖 group/child
  const query = { ...route.query, group: groupKey } as Record<string, string | string[] | null>
  if (childKey) query.child = childKey
  else delete query.child
  router.replace({ query })
}

function selectGroup(group: ModuleGroup) {
  activeGroupKey.value = group.key
  activeChildKey.value = group.children?.[0]?.key ?? ''
  writeQuery(group.key, activeChildKey.value)
}

function selectChild(child: ModuleChild) {
  activeChildKey.value = child.key
  writeQuery(activeGroupKey.value, child.key)
}
</script>

<style scoped>
.browser {
  margin: 0;
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--aies-border);
  border-radius: var(--aies-radius-lg);
  background: var(--aies-surface);
  box-shadow: var(--aies-shadow);
  overflow: hidden;
}
.l2-bar {
  margin: 0;
  display: flex;
  align-items: stretch;
  gap: 4px;
  padding: 6px 10px 0;
  border-bottom: 1px solid var(--aies-border);
  background: var(--aies-surface);
  overflow-x: auto;
  scrollbar-width: thin;
  flex: none;
}
.l2-item {
  margin: 0;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 11px 16px;
  border: none;
  border-bottom: 2px solid transparent;
  background: transparent;
  color: var(--aies-ink3);
  font-family: inherit;
  font-size: 13.5px;
  white-space: nowrap;
  cursor: pointer;
  transition:
    color var(--aies-t),
    border-color var(--aies-t),
    background var(--aies-t);
}
.l2-item:hover {
  color: var(--aies-brand);
  background: var(--aies-paper);
}
.l2-item.active {
  color: var(--aies-brand);
  border-bottom-color: var(--aies-brand);
  font-weight: 600;
}
.l2-user {
  margin-left: auto;
  align-self: center;
  display: flex;
  align-items: center;
  flex: none;
  padding: 0 6px 6px 14px;
}
.browser-body {
  margin: 0;
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: 178px 1fr;
}
.browser-body.no-l3 {
  grid-template-columns: 1fr;
}
@media (max-width: 960px) {
  .browser-body {
    grid-template-columns: 150px 1fr;
  }
}
.additional-views { display: grid; gap: 6px; padding: 12px 8px; font-size: 12px; }
.additional-views select {
  width: 100%;
  padding: 5px;
  border: 1px solid var(--el-border-color);
  border-radius: 6px;
  color: var(--el-text-color-primary);
  background: var(--el-bg-color);
}
.l3-nav {
  margin: 0;
  min-height: 0;
  overflow-y: auto;
  border-right: 1px solid var(--aies-border);
  padding: 12px 8px;
  background: var(--aies-paper);
  scrollbar-width: thin;
}
.l3-title {
  margin: 0 0 8px;
  padding: 0 10px;
  font-size: 11px;
  letter-spacing: 0.1em;
  color: var(--aies-ink3);
}
.l3-item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 10px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--aies-ink2);
  font-family: inherit;
  font-size: 13px;
  text-align: left;
  cursor: pointer;
  transition:
    background var(--aies-t),
    color var(--aies-t);
}
.l3-item + .l3-item {
  margin-top: 2px;
}
.l3-item:hover {
  background: var(--aies-surface);
  color: var(--aies-ink);
}
.l3-item.active {
  background: var(--aies-brand-soft);
  color: var(--aies-brand);
  font-weight: 600;
}
.content {
  margin: 0;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding: 0;
}
.placeholder {
  padding: 40px 0;
  text-align: center;
  font-size: 13px;
  color: var(--aies-ink3);
}
</style>
