# 学生端重构与新功能任务清单

> 状态：全部完成（F1~F9）；遗留项见 spec.md「明确不做」。

## F1 提交链路重构（P0）
- [x] 新增 `frontend/src/composables/useFileUpload.ts`（校验/进度/速度/取消/重试）。
- [x] 重构 `views/StudentSubmit.vue`：接入 composable、taskId 非法拦截、已截止/已关闭拦截、最新版本回显。

## F2 提交档案拆分（P0）
- [x] 新增 `utils/metric.ts`、`utils/error.ts`。
- [x] 新增 `composables/useSubmissionActions.ts`（取消/申诉/统一下载）。
- [x] 新增 `components/business/SubmissionDetailDrawer.vue`。
- [x] 新增 `components/business/EvaluationPreviewDialog.vue`（申诉限 500 字、响应式宽度）。
- [x] 重构 `views/StudentSubmissions.vue`：替换内联弹层、得分列、实时单行更新、成绩趋势。

## F3 任务卡与任务列表（P1）
- [x] 新增 `utils/taskState.ts`。
- [x] `components/ui/TaskCard.vue`：键盘可访问、提交徽标、窄屏不溢出。
- [x] `views/StudentTasks.vue`：提交状态筛选、已截止卡「查看提交档案」、整卡点击兜底。

## F4 通知中心（P1）
- [x] 后端 `NotificationController/Service` 新增 `/page`（page/size/type/unread）。
- [x] 前端 API + `NotificationView.vue`：类型/未读筛选、分页、统一时间格式。

## F5 评价报告（P2）
- [x] `views/EvaluationReport.vue`：40400 处理、500 字申诉入口、评价进度时间线、指标工具。

## F6 任务列表“我的提交状态”（P2）
- [x] `TaskVO` 四字段 + `TaskService.fillMySubmissionStatus` + `submitState` 过滤。
- [x] `TaskController` 透传 `submitState`。
- [x] `SubmissionMineVO.totalScore` + `SubmissionService.mine` 回填。

## F7 截止提醒（P3）
- [x] `NotificationMapper.countByTypeAndLink`、`UserMapper.selectStudentIdsByClassId`。
- [x] 新增 `DeadlineReminderService`（24h 内、按任务/学生去重）。
- [x] `ScheduledMaintenanceService` 挂定时入口。

## F8 聊天体验（P5）
- [x] `ChatView.vue`：按联系人草稿持久化、回到底部按钮、失败可点击重试。
- [x] 附件/已读回执不做，记入遗留项。

## F9 验证与收尾
- [x] `mvn -q -Djacoco.skip=true test`（339 例通过）、`mvn -q checkstyle:check`、`mvn -q -DskipTests package`。
- [x] `cd frontend && npm run build`（vue-tsc + vite 构建通过）。
- [x] 容器重建与启动级回归：`app` 健康检查 `{"code":0,"data":"ok"}`（8080），nginx 首页 200（8082）；登录态 UI 逐页走查未执行（无可用测试账号）。
