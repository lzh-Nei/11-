# 学生端界面重构与新功能规格（Spec）

## 目标与本轮边界
按既定顺序完成学生端（`frontend/src/views/Student*.vue`、`ChatView.vue`、`EvaluationReport.vue`、`NotificationView.vue` 及其组件）重构与增强，并在后端做**加法式**字段/接口补充。约束：V1 冻结，不新增迁移；权限沿用 `PermissionConstants`；前端 Vue3 + TS + Element Plus；不新增 MQ；不主动 commit/push。验证口径：后端 `mvn -q -Djacoco.skip=true test`、`mvn -q checkstyle:check`、`mvn -q -DskipTests package`；前端 `npm run build`。

## 一、P0 提交链路重构

### 1.1 新增 `frontend/src/composables/useFileUpload.ts`
- 导出常量 `ALLOWED_EXT = ['docx','pdf']`、`MAX_BYTES = 20*1024*1024`。
- `validateFile(raw): string | null`：扩展名/大小非法返回中文原因（文案与现状一致）。
- `useFileUpload()` 返回：
  - 状态：`file / uploading / failed / percent / sentBytes / speed`
  - `pick(raw: File): boolean`（校验+重置进度）
  - `submit(taskId: number): Promise<SubmissionVO | null>`（`submissionApi.submit`，1s 采样速度，`AbortController`，成功/失败 toast 与原逻辑一致；失败返回 null 并置 `failed=true`）
  - `cancel()`（中止并清空文件/进度，toast「已取消本次上传」）
  - `reset()`
- `onBeforeUnmount` 清理定时器与控制器。

### 1.2 修改 `frontend/src/views/StudentSubmit.vue`
- 删除内联上传状态机（`uploading/percent/speed/controller/timer` 等），改用 `useFileUpload`。
- `taskId = Number(route.params.id)`；`Number.isInteger(taskId) && taskId > 0` 不成立时直接渲染 `ErrorState`「任务编号无效」，不发请求。
- `load()` 后计算 `closed = task.status === 'CLOSED' || new Date(task.deadline).getTime() <= Date.now()`：
  - `closed=true`：展示 `el-alert`（error，不可关闭）「任务已截止/已关闭，无法继续提交」；隐藏上传区与提交按钮。
  - 最新版本优先取 `task.myLatestVersion`，为空时回退 `submissionApi.mine(1,1,taskId)`。
- 提交按钮沿用 `ConfirmAction`；提交成功后 `latestVersion = vo.versionNo`。

## 二、P0 提交档案拆分

### 2.1 新增 `utils/metric.ts`
`toMetricRecord(src: Record<string, number> | null | undefined): Record<string, number>`：空值/非法值归 0，保持雷达形状。

### 2.2 新增 `utils/error.ts`
- `apiErrorCode(e): number | null`（拦截器 reject 的 `{code}` 或 axios `response.data.code` / `status`）。
- `apiErrorMessage(e, fallback): string`。
- `isForbidden(e): boolean`：`403 / 40301 / 40400`。

### 2.3 新增 `composables/useSubmissionActions.ts`
- `cancelSubmission(row, done?)`：`ElMessageBox.confirm` 后调 `submissionApi.cancel`，成功 toast 并回调 `done`。
- `appealEvaluation(evaluationId, reason)`：调 `evaluationApi.appeal`，返回结果或 null；toast 文案含改派教师名。
- `downloadSubmission(id, fileName)`：`submissionApi.download` → `saveBlob`（统一流式下载，不再 `window.open`）。
- 所有失败走 `toast.error(apiErrorMessage(...))`。

### 2.4 新增 `components/business/SubmissionDetailDrawer.vue`
- Props：`modelValue: boolean`、`submissionId: number | null`；Emits：`update:modelValue`。
- 打开时拉 `submissionApi.detail`；三态：骨架 / `ErrorState`（可重试）/ 内容。
- 内容：`el-descriptions`（文件名、版本、类型、解析状态、评价状态）+ 下载按钮（流式 Blob）+ 文本预览（≤2000 字）。
- 响应式：`size="min(560px, 96vw)"`。

### 2.5 新增 `components/business/EvaluationPreviewDialog.vue`
- Props：`modelValue`、`evaluationId: number | null`、`title: string`、`refreshToken?: number`；Emits：`update:modelValue`、`changed`。
- 打开或 `refreshToken` 变化时拉 `evaluationApi.detail`；三态齐全。
- 内容：`ScoreDisplay` + `StatusTag` + 版本/时间/复核教师或 AI 模型 + `DimensionRadar` + `SuggestionList`。
- 底部：申诉状态标签（PENDING/RESOLVED）、「申请复核」（仅 `REVIEWED` 且无 `appealStatus`，`ElMessageBox.prompt` textarea，**限 500 字**，validator 同时校验非空与长度）、「完整报告」、关闭。
- 响应式：`width="min(760px, 94vw)"`。

### 2.6 修改 `views/StudentSubmissions.vue`
- 删除内联抽屉/评价弹窗/取消逻辑，改用 2.4、2.5、2.3。
- 指标分改用 `toMetricRecord`。
- 表格新增「得分」列（`row.totalScore ?? '—'`）。
- 实时事件 `evaluation.updated`：
  - 按 `data.submissionId` 在 `rows` 中定位；命中则仅调 `submissionApi.detail(id)` 合并 `parseStatus/evaluationStatus/evaluationId`，并让已打开的同 `evaluationId` 弹窗 `refreshToken++`；
  - 未命中才整页 `load()`（不再无条件刷新整表）。
- 新增「成绩趋势」：挂载后额外拉 `submissionApi.mine(1,100)`，按 `createTime` 升序取每任务最新版本且 `totalScore != null` 的点；≥2 个点时用 `ChartPanel + ScoreTrend` 展示，否则隐藏。

## 三、P1 公共状态与任务卡

### 3.1 新增 `utils/taskState.ts`
- `isTaskOverdue(t)`、`canSubmitTask(t)`、`taskStateNote(t)`（替换 `StudentTasks` 内联函数）。
- `taskSubmitLabel(t)`：`EVALUATED → '已评价'`、`SUBMITTED → '已提交 v{myLatestVersion}'`、否则 `null`。

### 3.2 修改 `components/ui/TaskCard.vue`
- 可访问性：`clickable` 时增加 `role="button"`、`tabindex="0"`、`aria-label`，支持 Enter/Space 触发 `open`。
- 状态区增加提交徽标（`taskSubmitLabel`），颜色按已提交/已评价区分。
- 标题 `min-width:0` + 省略号，避免窄屏溢出。

### 3.3 修改 `views/StudentTasks.vue`
- 改用 `taskState` 工具函数。
- 新增第二行筛选：提交状态 `全部 / 待提交 / 已提交`，对应 `taskApi.list(..., submitState)`。
- 卡片操作区：
  - 可提交 → 「提交作业 ↗」；
  - 已截止/已关闭 → 「查看提交档案」按钮，点击 `openWindow('/submissions')`；
  - 整卡点击：可提交 → 提交页；不可提交 → 提交档案（消除“点击无反应”）。

## 四、P1 通知中心

### 4.1 后端新增分页接口
- `NotificationController`：`GET /api/notifications/page?page&size&type&unread`（登录即可）。
- `NotificationService.page(userId, page, size, type, Boolean unread)`：`selectPage`，按 id 倒序，`type` 精确过滤，`unread=true/false` 过滤 `read_flag`；`size` 上限 100。
- 保留原 `GET /notifications` 以兼容铃铛下拉。

### 4.2 前端 `api/notification.ts` + `views/NotificationView.vue`
- 新增 `page(page, size, type?, unread?) → PageResult<AppNotification>`。
- 页面新增类型 chips（全部/评价/复核/申诉/消息/系统/截止提醒）与「只看未读」开关；分页 20/页；四态齐全；删除冗余 `shortTime`，统一 `formatDateTime`。
- 已读/全部已读后仅更新当前页数据与 `store.unread`。

## 五、P2 评价报告页

### 5.1 修改 `views/EvaluationReport.vue`
- 指标分改用 `toMetricRecord`；错误处理改用 `utils/error`，`40400` 与 `403/40301` 同判为无权并给同形文案。
- `REVIEWED` 且无 `appealStatus` 时显示「申请复核」按钮（textarea ≤500 字，validator 校验长度），成功后刷新。
- 新增「评价进度」`el-timeline`：提交 → AI 评价（PENDING/AI_DONE/FAILED）→ 教师复核（REVIEWED）→ 申诉（PENDING/RESOLVED），节点时间取 `updateTime`；失败/申诉状态文案明确。
- 申诉状态标签显示于元信息区。

## 六、P3 后端任务列表补充“我的提交状态”

### 6.1 `dto/TaskVO.java`
新增（均为加法字段，教师/管理员为 null）：
`String mySubmissionStatus`（`SUBMITTED/EVALUATED`）、`Integer myLatestVersion`、`Long myEvaluationId`、`BigDecimal myTotalScore`。

### 6.2 `service/TaskService.java`
- 注入 `EvaluationResultMapper`。
- `list(..., String submitState, ...)`：学生分支中
  - `submitState='SUBMITTED'` → `inSql(Task::getId, "SELECT task_id FROM submission WHERE student_id={uid} AND (canceled=0 OR canceled IS NULL)")`
  - `submitState='PENDING'` → `notInSql(...)`（同子查询，排除已提交任务）
  - 非法值忽略；`uid` 取自 `principal.userId()`（long，无拼接风险）。
- 新增 `fillMySubmissionStatus(records, studentId)`：
  - 查该生在这些任务下 `canceled=0` 的提交，按 `versionNo` 取每任务最新一条；
  - 批量查 `evaluation_result`；有评价则回填 `myEvaluationId/myTotalScore`，状态 `AI_DONE|REVIEWED → EVALUATED`，其余 `SUBMITTED`。
- `list` 与学生 `getById` 均调用该方法。

### 6.3 `controller/TaskController.java`
`GET /api/tasks` 增加可选 `submitState` 参数并透传。

### 6.4 `dto/SubmissionMineVO.java` + `SubmissionService`
- 新增 `BigDecimal totalScore`；`from(...)` 增加重载（旧 3 参重载保留，totalScore=null）。
- `mine()` 回填 `er.getTotalScore()`。

## 七、P4 截止前提醒（站内通知）

### 7.1 `mapper/NotificationMapper.java`
新增 `long countByTypeAndLink(userId, type, link)`。

### 7.2 `mapper/UserMapper.java`
新增 `List<Long> selectStudentIdsByClassId(long classId)`（复用角色 JOIN，`status=1`）。

### 7.3 新增 `service/DeadlineReminderService.java`
- `int remind(LocalDateTime now, int aheadHours)`：
  - 查 `status=PUBLISHED` 且 `deadline ∈ (now, now+aheadHours]` 的任务（上限 200）；
  - 每个任务取班级学生；若该生不存在 `type='DEADLINE' AND link='/tasks/{id}/submit'` 的通知，则
    `notify(studentId, "DEADLINE", "任务即将截止", "《标题》将于 yyyy-MM-dd HH:mm 截止，请及时提交", "/tasks/{id}/submit")`；
  - 返回新增条数；异常只记日志。

### 7.4 `service/ScheduledMaintenanceService.java`
注入并新增定时入口：
`@Scheduled(fixedDelayString="${schedule.deadline-remind-ms:1800000}", initialDelayString="${schedule.deadline-remind-initial-ms:120000}")`，提前 24 小时提醒。

## 八、P5 聊天体验（不涉及表结构）

### 8.1 `views/ChatView.vue`
- 草稿按联系人持久化：`localStorage['chat:draft:{peerId}']`，切换会话/输入时读写。
- 消息区滚动离底 >120px 时显示「回到底部」悬浮按钮；新消息/发送后自动回底。
- 发送失败保留草稿，错误文案可点击重试。
- 「附件/已读回执」需要新增表与对象存储链路，本轮**不做**，列入遗留项。

## 九、验证步骤
1. 后端：`mvn -q -Djacoco.skip=true test` → `mvn -q checkstyle:check` → `mvn -q -DskipTests package`。
2. 前端：`cd frontend && npm run build`。
3. 手工回归（必要时重启 compose app）：
   - 学生任务列表：提交状态筛选、徽标、已截止卡「查看提交档案」；
   - 提交页：非法 taskId、已截止拦截、上传取消/重试、成功后版本回显；
   - 提交档案：详情抽屉、评价弹窗、500 字申诉、得分列、成绩趋势、实时单行更新；
   - 评价报告：40400 文案、申诉按钮、进度时间线；
   - 通知中心：类型/未读筛选与分页、全部已读；
   - 等待定时任务（或临时缩小提醒窗口）验证 DEADLINE 通知只发一次。

## 明确不做
- 不新增数据库迁移、不改 V1；
- 聊天附件与已读回执（需新表/新对象链路）；
- 服务端草稿箱、教师反馈线程、OCR/邮件提醒。
