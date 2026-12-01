# UI 审计与全文搜索实现计划

## Context

用户要求先按 7 项前端体验标准做审计并补齐缺口，再落地一套完整的全文搜索（倒排索引、分词、联想、防抖、ES+Canal 同步、BM25、search_after）。

当前工程：Vue3 + TS + Element Plus（`frontend`），Spring Boot 3.2.5（`backend`）。已有共享四态组件（`AppSkeleton` / `EmptyState` / `ErrorState` / `DataTableShell`）和统一的 `PageShell` / `PageHeader`，基础不差；主要缺口在**全局交互状态（focus/disabled）**、**表单错误定位**、**窄屏溢出**和**全局搜索入口**。后端此前没有任何全文检索能力。

前置状态：后端 8082 已停止（为重新打包让路）；前端 Vite 5173 仍在运行。后端搜索代码由子代理并行实现，本计划中的后端部分只描述契约与验收，不重复其工作。

---

## 一、前端 UI 审计与优化

### 1. 审计结论（7 项 → 具体问题）

| 维度 | 现状 | 需要处理 |
|---|---|---|
| 一致性 | 按钮均为纯文字、无图标，基本一致；但“刷新清单 / 刷新 / 查询”混用 | 统一列表页重载动作为「刷新」；保留「查询」用于筛选提交 |
| 层级 | `PageHeader` 22px / 面板标题 15px 层级清晰 | 保持；把面板标题统一为 15px/600 + 12.5px 副题（`EvaluationSearchPanel` 已是该口径） |
| 栅格与基线 | 已有 16/24 间距 token；`body` 无基准字号/行高 | 在 `style.css` 增加基准 `font-size:14px; line-height:1.6`，让跨组件文字走同一基线 |
| 对比度与状态 | `--aies-ink3 #78716c` 在暖纸底约 4.46:1，略低于 AA；自定义 chip/nav 无 `focus-visible`/禁用态 | 微调 `--aies-ink3`；补全局 `:focus-visible`；补 chip 的 disabled/focus |
| 响应式 | 侧栏 900px 折叠已做；`FileCenterView` 工具栏不换行、查询类工具栏写死宽度 | 工具栏统一 `flex-wrap`；窄屏输入框 100% |
| 表单防错 | `TaskForm` 用 `:disabled="!canSubmit"`，按钮禁用后点击无提示，用户不知道差什么 | 去掉禁用，改为点击后给出具体缺项提示（已有 `submit()` 校验逻辑） |
| 空/加载/错误 | 主要数据页已用 `DataTableShell` 四态 | 新搜索结果页按同一四态规范实现 |

补充已确认事实：
- `src/style.css` 未定义 `--aies-ink4` / `--aies-mono` / `--aies-sans`，组件里靠 fallback 兜底（`TaskFilterBar`、`UsersPanel`、`FileCenterView`）。
- 全站没有全局 `:focus-visible` 样式。
- `SuggestionList.vue` 是“AI 评语分条渲染”，不是搜索联想，需新建搜索联想组件。
- 请求封装 `src/api/request.ts`：`baseURL '/api'`、自动注入 JWT、`code===0` 解包 `data`、错误已统一 `ElMessage`；搜索 API 直接复用即可。

### 2. 修改清单

**全局设计层**
- `frontend/src/style.css`
  - 定义缺失 token：`--aies-ink4: #a8a29e`、`--aies-mono`、`--aies-sans`、`--aies-focus-ring`。
  - `body` 增加基准字号 14px、`line-height:1.6`。
  - 增加全局 `:focus-visible { outline: 2px solid var(--aies-brand); outline-offset: 2px; }`，并给自定义可点击元素（chip、nav-item）显式 focus 样式。
  - 将 `--aies-ink3` 调至约 `#6f6862`，使小号辅助文字达到 AA。
  - 增加 `@media (prefers-reduced-motion: reduce)` 关闭过渡。

**一致性 / 响应式 / 状态**
- `frontend/src/components/ui/TaskFilterBar.vue`：chip 增加 `:disabled`、`focus-visible`、`aria-pressed`。
- `frontend/src/views/FileCenterView.vue`：「刷新清单」→「刷新」；`.toolbar` 增加 `flex-wrap: wrap`；窄屏输入/下拉 100%。
- `frontend/src/components/teaching/EvaluationSearchPanel.vue`：工具栏写死宽度改为 `min-width` + 窄屏 100%；列表改由新的全局搜索接口驱动可选（本期保留本地筛选，仅做样式与防错修正）。
- `frontend/src/components/admin/UsersPanel.vue`：搜索框加 `maxlength`；保持「查询」；无其他结构改动。
- `frontend/src/components/tasks/TaskForm.vue`：移除提交按钮的 `:disabled="!canSubmit"`，保留 `:loading`；点击时用现有 `submit()` 输出具体缺项。
- `frontend/src/components/business/LoginForm.vue`：补 `el-form` 规则（账号/密码/验证码必填），错误定位到字段；账号框 `autofocus`、`maxlength`；输入框回车提交；提交中禁用重复提交。

> 不做：全站图标库替换、组件视觉重构、所有分析面板逐个重写——超出“全局设计层 + 关键页面”的范围。

---

## 二、全文搜索

### 1. 后端（子代理并行实现，本计划只约验收）

新增包 `com.aies.search`：`SearchProperties`、`SearchHit/SearchPage/Suggestion/SuggestPage`、`SearchService`、`MysqlSearchService`（默认，`search.es.enabled=false`）、`EsSearchService`（`search.es.enabled=true`）、`SearchIndexSyncService`、`CanalSearchSyncClient`、`SearchController`；`pom.xml` 仅加 `canal.client`；`application.yml` 加 `search.*`；Flyway 新增 `V5__search_fulltext.sql`（四张表 ngram FULLTEXT）。

对外契约（前端严格按此对接）：
- `GET /api/search?q=&type=all|task|submission|evaluation|user&size=20&cursor=`
  → `data: { records:[{id,type,title,snippet,url,score,meta}], total, nextCursor, tookMs, engine }`
- `GET /api/search/suggest?q=&limit=8`
  → `data: { records:[{text,type,count,url}], tookMs, engine }`
- `type` 的 `user` 仅 ADMIN 返回；q 为空返回空结果；size 1~50。

### 2. 前端

**新增 `frontend/src/api/search.ts`**
- 类型 `SearchHit / SearchPage / Suggestion / SuggestPage`。
- `searchApi.search(params)`、`searchApi.suggest(q, limit)`，复用 `request`。

**新增 `frontend/src/components/layout/GlobalSearch.vue`**
- 形态：顶栏搜索框（放大镜图标 + 输入 + `⌘K` 提示）。
- 交互：300ms 防抖；输入 ≥1 字符请求联想；↑/↓ 选择、Enter 打开、Esc 关闭；点击外部关闭。
- 状态：加载（“搜索中…”）、空（“没有匹配项，按 Enter 查看全部结果”）、错误（“联想加载失败，可回车直接搜索”）。
- 联想分组按 `type` 显示中文标签（任务/提交/评价/用户），底部固定「查看全部结果 →」。
- `role="combobox"/listbox`，键盘可达。

**新增 `frontend/src/views/SearchView.vue` + 路由 `/search`**
- `router/index.ts` 在 `/`（AppLayout）children 下加 `{ path:'search', name:'search', component: SearchView }`。
- 读取 `route.query.q/type`；类型 tab：全部/任务/提交/评价/用户。
- 首次加载用 `AppSkeleton`；错误用 `ErrorState`（可重试）；空用 `EmptyState`（引导返回功能模块）。
- 结果项：标题（关键词高亮）、摘要高亮、类型标签、相关度分数；点击跳 `hit.url`。
- 分页：底部「加载更多」使用 `nextCursor` 调 `search_after`；显示 `引擎：Elasticsearch/MySQL · 耗时 xx ms`。

**修改 `frontend/src/components/layout/AppLayout.vue`**
- `content-topbar` 改为始终渲染：左侧 `GlobalSearch`，右侧 `UserBadge`（`/modules` 页已有 `UserBadge`，此处隐藏避免重复）。
- 窄屏：顶栏与搜索框自适应，≤600px 时搜索框占满可用宽度。

**关键词高亮**
- 在 `SearchView` / `GlobalSearch` 内用 `v-html` 前先转义 HTML，再按查询词包 `<mark>`，避免 XSS。

---

## 三、验证

1. 后端：`backend` 下 `mvn package`（参数逐个加引号）exit 0。
2. 启动 8082（保持原有环境变量：DB `ai_evaluate_qq`、FILESTORE_MODE=local 等），确认 Flyway 已应用到 V5。
3. 登录取 token 后：
   - `GET /api/search?q=任务&type=all` 返回 `records/total/nextCursor/engine`；
   - 带 `cursor` 再请求，结果不重复（search_after 生效）；
   - `GET /api/search/suggest?q=任` 返回联想；
   - 学生账号搜索不应看到他人提交（权限过滤）。
4. 前端：`npm run build` 通过；5173 登录后验证顶栏搜索（输入即联想、防抖、键盘导航）与 `/search` 结果页四态、加载更多。
5. 回归：登录页、任务列表、用户管理、文件中心在 1440px 与 390px 宽度下无横向溢出，按钮禁用/加载/聚焦可见。

---

## 四、取舍与风险

- 本地无 ES/Canal：默认走 MySQL ngram 降级，ES/Canal 代码通过配置开关启用，属于“可运行降级 + 完整生产实现”。
- ES 走 OkHttp REST 而非官方客户端，避免大依赖与本地构建风险；`CanalSearchSyncClient` 依赖 `canal.client`，若依赖构建失败需回报并按备选方案处理。
- UI 改动聚焦“全局设计层 + 关键页面”，不逐页重写，避免回归风险。
