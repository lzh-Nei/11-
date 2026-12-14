# AIES 接口测试用例 v2（Kafka + ES 版）

共 67 条，按 113 个接口筛出的核心路径。每条的请求参数、期望结果见下表，对应 Postman 集合 `AIES-postman-v2.json`（可直接导入 Apifox）。

## 执行顺序（很重要）

1. 先起环境：Redis(6379) → Kafka(9092) → ES(9200) → 后端(8080)，`start-aies.bat` 一键拉起。

2. 跑 `00-准备` 组拿三个角色的 token（验证码步骤见下节）。

3. 再按 01 → 11 顺序跑。退出登录在最后一组末尾，它会让 adminToken 立即失效。

4. Kafka/ES 没起来时，03-提交、05-搜索、09-Kafka 三组必然失败，属环境问题，不算代码缺陷。

## 验证码怎么过

图形验证码是强校验，明文只存在 Redis，Apifox 读不到，所以登录是唯一需要手工介入的地方：

1. 跑 `TC-PREP-00`，响应里的 `captchaId` 自动写入环境变量。

2. PowerShell 执行 `redis-cli -a pass4Redis -n 0 GET auth:captcha:{captchaId}`，把 4 位明文填进环境变量 `captchaCode`。

3. 跑 `TC-PREP-01/02/03`。**验证码一次性**，换角色要重复第 1-2 步。

4. 嫌麻烦就跑 `python login_helper.py`：自动取码 + 登录三角色，token 直接写入 `AIES-env-v2.json`，导入 Apifox 环境后跳过整组 00。

## 测试环境

- 后端 `http://localhost:8080`，前端 `http://localhost:5173`

- 测试账号：`admin` / `teacher` / `student`，密码统一 `Aies@123456`

- 分页统一 `page` / `size`；评价历史是 `cursor` / `limit`，别混用

## 00-准备

| 编号 | 用例 | 方法与路径 | 前置条件 | 期望 |
|---|---|---|---|---|
| TC-PREP-01 | admin 登录并写入 adminToken<br><sub>管理员，后续管理端用例依赖此 token</sub> | POST `/api/auth/login` | 先 GET /api/auth/captcha 拿 captchaId，再从 Redis 读明文 | `code=0` |
| TC-PREP-02 | teacher 登录并写入 teacherToken<br><sub>教师，任务/复核/报表用例依赖此 token</sub> | POST `/api/auth/login` | 同 TC-PREP-01 | `code=0` |
| TC-PREP-03 | student 登录并写入 studentToken<br><sub>学生，提交/我的列表/权限用例依赖此 token</sub> | POST `/api/auth/login` | 同 TC-PREP-01 | `code=0` |
| TC-PREP-00 | 取图形验证码（所有登录的前置）<br><sub>明文只在 Redis：redis-cli -a pass4Redis -n 0 GET auth:captcha:{captchaId}，手工填进 captchaCode；一次性，登录失败或换角色都要重取</sub> | GET `/api/auth/captcha` | 必须是第一条执行 | `code=0` |

## 01-认证

| 编号 | 用例 | 方法与路径 | 前置条件 | 期望 |
|---|---|---|---|---|
| TC-AUTH-02 | 登录-密码错误<br><sub>实测：HTTP 401 + code 40101「账号或密码错误」；验证码一次性，失败后需重新取码</sub> | POST `/api/auth/login` | TC-AUTH-01 取码 | HTTP 401 + `code=40101` |
| TC-AUTH-03 | 登录-验证码错误<br><sub>验证码不匹配，期望业务码非 0</sub> | POST `/api/auth/login` | TC-AUTH-01 取码 | HTTP 不限，业务码非 0 |
| TC-AUTH-04 | 登录-缺少必填参数<br><sub>触发参数校验，期望 HTTP 400 或业务码非 0</sub> | POST `/api/auth/login` | 无 | HTTP 不限，业务码非 0 |
| TC-AUTH-05 | 刷新令牌（RT 旋转）<br><sub>旧 RT 用后即废，再刷一次应失败</sub> | POST `/api/auth/refresh` | TC-PREP-01 已拿到 adminRefreshToken | `code=0` |
| TC-AUTH-06 | 刷新令牌-无效 RT<br><sub>无效 RT 返回 40101</sub> | POST `/api/auth/refresh` | 无 | `code=40101` |
| TC-AUTH-07 | 当前登录用户信息<br><sub>返回角色与权限点列表</sub> | GET `/api/auth/me` | admin 已登录 | `code=0` |
| TC-AUTH-09 | 注册-弱密码<br><sub>密码强度不足返回 30013</sub> | POST `/api/auth/register` | 取码 | `code=30013` |
| TC-AUTH-10 | 忘记密码-统一文案（防枚举）<br><sub>无论账号/邮箱是否存在，返回同一段文案，用于防账号枚举</sub> | POST `/api/auth/password/forgot` | 取码 | `code=0` |

## 02-任务

| 编号 | 用例 | 方法与路径 | 前置条件 | 期望 |
|---|---|---|---|---|
| TC-TASK-01 | 创建任务-成功（指标和=100）<br><sub>新建任务为草稿态，指标权重之和必须等于 100</sub> | POST `/api/tasks` | teacher 已登录 | `code=0` |
| TC-TASK-02 | 创建任务-指标和≠100<br><sub>Σ权重≠100 返回 40001</sub> | POST `/api/tasks` | teacher 已登录 | `code=40001` |
| TC-TASK-03 | 创建任务-截止时间非法<br><sub>deadline 早于当前返回 30006</sub> | POST `/api/tasks` | teacher 已登录 | `code=30006` |
| TC-TASK-04 | 任务列表-教师视角<br><sub>教师只看本人创建的任务</sub> | GET `/api/tasks?page=1&size=10` | teacher 已登录 | `code=0` |
| TC-TASK-05 | 任务列表-学生视角（仅本班已发布）<br><sub>学生只能看到本班 PUBLISHED 状态任务，越界数据不应出现</sub> | GET `/api/tasks?page=1&size=10` | student 已登录 | `code=0` |
| TC-TASK-06 | 任务详情<br><sub>按角色视角裁剪字段</sub> | GET `/api/tasks/{id}（id={{taskId}}）` | TC-TASK-01 已建任务 | `code=0` |
| TC-TASK-07 | 发布任务 DRAFT→PUBLISHED<br><sub>发布后指标集锁定，不可再改</sub> | POST `/api/tasks/{id}/publish（id={{taskId}}）` | TC-TASK-01 已建任务 | `code=0` |
| TC-TASK-08 | 编辑已发布任务（应被拒）<br><sub>状态机拒绝，期望业务码非 0（具体码以实际为准）</sub> | PUT `/api/tasks/{id}（id={{taskId}}）` | TC-TASK-07 已发布 | HTTP 不限，业务码非 0 |

## 03-提交

| 编号 | 用例 | 方法与路径 | 前置条件 | 期望 |
|---|---|---|---|---|
| TC-SUB-01 | 提交作业-成功（异步入队）<br><sub>返回成功仅代表入队；解析/评测由 Kafka 异步完成</sub> | POST `/api/submissions?taskId={{taskId}}` | TC-TASK-07 任务已发布且未截止 | `code=0` |
| TC-SUB-02 | 提交后轮询状态直至完成<br><sub>需循环调用：PENDING→解析中→SUCCESS；异步链路核心验证点。本地模式因签名URL缺陷当前返回 500（BUG-07）</sub> | GET `/api/submissions/{id}（id={{submissionId}}）` | TC-SUB-01 已提交 | `code=0` |
| TC-SUB-03 | 提交-任务已截止<br><sub>超过截止时间返回 40002</sub> | POST `/api/submissions?taskId={{expiredTaskId}}` | 找一个 deadline 已过且已发布的任务 | `code=40002` |
| TC-SUB-04 | 提交-文件格式不支持<br><sub>非 doc/docx/pdf 返回 30001</sub> | POST `/api/submissions?taskId={{taskId}}` | 任务未截止 | `code=30001` |
| TC-SUB-05 | 我的提交列表<br><sub>服务端按本人过滤，不应出现他人提交</sub> | GET `/api/submissions/mine?page=1&size=10` | student 已登录 | `code=0` |
| TC-SUB-06 | 提交详情-越权访问他人（同形 40400）<br><sub>实测 HTTP 404 + code 40400「请求的资源不存在」；越权与不存在同形，避免 ID 枚举。手工验越权时把 id 换成 otherSubmissionId</sub> | GET `/api/submissions/{id}（id=999999）` | 用他人 submissionId | HTTP 404 + `code=40400` |
| TC-SUB-07 | 取消提交<br><sub>仅学生本人、且评价未完成时可取消</sub> | POST `/api/submissions/{id}/cancel（id={{submissionId}}）` | TC-SUB-01 已提交且未完成评价 | `code=0` |
| TC-SUB-08 | 下载提交文件（流式）<br><sub>返回二进制流，只断言状态码，Content-Type 人工核对</sub> | GET `/api/submissions/{id}/download/stream（id={{submissionId}}）` | TC-SUB-01 已提交 | HTTP 200（只校验状态码） |

## 04-评测

| 编号 | 用例 | 方法与路径 | 前置条件 | 期望 |
|---|---|---|---|---|
| TC-EVAL-01 | 评价详情-学生看本人<br><sub>学生仅限本人，越权走 40400 同形</sub> | GET `/api/evaluations/{id}（id={{evaluationId}}）` | 评测已完成 | `code=0` |
| TC-EVAL-02 | 评价历史版本分页（教师视角）<br><sub>倒序 + 游标分页，参数是 limit 不是 size；返回 list/nextCursor/hasMore</sub> | GET `/api/evaluations/{id}/history（id={{evaluationId}}）?limit=10` | teacher 有 evaluation:history:view 权限 | `code=0` |
| TC-EVAL-07 | 学生查本人评价历史（权限缺口）<br><sub>实测 403：STUDENT 角色没有 evaluation:history:view 权限点，与控制器注释「STUDENT限本人」矛盾，登记 BUG-08</sub> | GET `/api/evaluations/{id}/history（id={{evaluationId}}）?limit=10` | 用本人的 evaluationId | HTTP 403 + `code=40301` |
| TC-EVAL-03 | 教师复核改分<br><sub>AI_DONE→REVIEWED，写入新版本</sub> | PUT `/api/evaluations/{id}/review（id={{evaluationId}}）` | 评测状态为 AI_DONE | `code=0` |
| TC-EVAL-04 | 触发重评<br><sub>重新投递评测命令到 Kafka</sub> | POST `/api/evaluations/{id}/re-evaluate（id={{evaluationId}}）` | 状态为 REVIEWED 或 FAILED | `code=0` |
| TC-EVAL-05 | 学生发起申诉<br><sub>申诉随机改派其他教师</sub> | POST `/api/evaluations/{id}/appeal（id={{evaluationId}}）` | 评价已复核 | `code=0` |
| TC-EVAL-06 | 学生撤回申诉<br><sub>仅 PENDING 可撤回</sub> | POST `/api/evaluations/appeals/{id}/withdraw（id={{appealId}}）` | 申诉状态为 PENDING | `code=0` |

## 05-搜索

| 编号 | 用例 | 方法与路径 | 前置条件 | 期望 |
|---|---|---|---|---|
| TC-SEARCH-01 | 全文检索-关键词命中<br><sub>实测返回 records/total/nextCursor/tookMs，没有 hits 字段，单条是 id/type/title/snippet/url/score。BUG-09 修复后此条实测 total=5、首条「任务1」</sub> | GET `/api/search?q=任务&type=all&size=10` | ES 已启动且索引已建 | `code=0` |
| TC-SEARCH-02 | 全文检索-空结果<br><sub>用无意义拉丁串测空结果（实测 0 条），空结果也应是 code=0 而非报错。别用中文无意义串：ngram 2-3 分会切出「存在」这类片段误命中</sub> | GET `/api/search?q=ktqwe&size=10` | 无 | `code=0` |
| TC-SEARCH-03 | 全文检索-学生看不到他人数据<br><sub>返回结果不应包含非本人提交/评价</sub> | GET `/api/search?q=测试&type=all&size=20` | 库中存在他人提交 | `code=0` |
| TC-SEARCH-04 | 全文检索-中文与特殊字符<br><sub>特殊字符（空格、&、引号）不应导致 500，实测正常返回</sub> | GET `/api/search?q=C2任务 & 测试"&size=10` | 无 | `code=0` |
| TC-SEARCH-05 | 全文检索-分页游标<br><sub>nextCursor 非空时带 cursor 再请求，结果不重复</sub> | GET `/api/search?q=任务&size=1` | TC-SEARCH-01 有命中 | `code=0` |

## 06-权限

| 编号 | 用例 | 方法与路径 | 前置条件 | 期望 |
|---|---|---|---|---|
| TC-RBAC-01 | 未携带 token 访问受保护接口<br><sub>实测：HTTP 401 + code 40101「未登录或登录已过期」，data 为空串</sub> | GET `/api/auth/me` | 无 | HTTP 401 + `code=40101` |
| TC-RBAC-02 | 无效 token<br><sub>签名不合法应 401 且业务码非 0</sub> | GET `/api/auth/me` | 无 | HTTP 401，业务码非 0 |
| TC-RBAC-03 | 学生调用教师接口<br><sub>实测 403+40301。必须传合法 body（≥2 指标且和=100），否则参数校验会先返回 30000 而测不到权限</sub> | POST `/api/tasks` | student 已登录 | HTTP 403 + `code=40301` |
| TC-RBAC-04 | 教师调用管理员接口<br><sub>实测：HTTP 403 + code 40301「无操作权限」</sub> | GET `/api/admin/users?page=1&size=10` | teacher 已登录 | HTTP 403 + `code=40301` |
| TC-RBAC-05 | 学生访问管理员 Kafka 接口<br><sub>实测 403+40301，演示接口仅管理员可见</sub> | GET `/api/admin/kafka/status` | student 已登录 | HTTP 403 + `code=40301` |
| TC-RBAC-06 | 修改他人个人资料<br><sub>只能改自己；服务端以 token 主体为准，不接受传他人 id</sub> | PUT `/api/profile` | student 已登录 | `code=0` |
| TC-RBAC-07 | 管理员用户列表<br><sub>管理员正常访问，作为 403 用例的对照</sub> | GET `/api/admin/users?page=1&size=10` | admin 已登录 | `code=0` |

## 07-通知

| 编号 | 用例 | 方法与路径 | 前置条件 | 期望 |
|---|---|---|---|---|
| TC-NOTI-01 | 通知列表<br><sub>实测 data 直接是数组（不是分页对象），铃铛下拉用的简单列表</sub> | GET `/api/notifications?size=30` | 无 | `code=0` |
| TC-NOTI-02 | 通知分页-按类型筛选<br><sub>unread=true 只看未读</sub> | GET `/api/notifications/page?page=1&size=20&unread=true` | 无 | `code=0` |
| TC-NOTI-03 | 标记单条已读<br><sub>只能标自己的通知</sub> | POST `/api/notifications/{id}/read（id={{notificationId}}）` | 存在未读通知 | `code=0` |
| TC-NOTI-04 | 未读数统计<br><sub>返回 {unread: N}，应与列表未读条数一致</sub> | GET `/api/notifications/unread-count` | 无 | `code=0` |

## 08-报表

| 编号 | 用例 | 方法与路径 | 前置条件 | 期望 |
|---|---|---|---|---|
| TC-REPORT-01 | 教师四图概览<br><sub>按任教任务聚合</sub> | GET `/api/reports/overview` | teacher 已登录 | `code=0` |
| TC-REPORT-02 | 学生个人四图<br><sub>仅统计本人提交</sub> | GET `/api/reports/overview/me` | student 已登录 | `code=0` |
| TC-REPORT-03 | 创建异步导出任务<br><sub>QUEUED→GENERATING→DONE/FAILED，异步任务</sub> | POST `/api/reports/exports` | 有可导出数据 | `code=0` |

## 09-Kafka

| 编号 | 用例 | 方法与路径 | 前置条件 | 期望 |
|---|---|---|---|---|
| TC-KAFKA-01 | 事件总线状态<br><sub>返回拓扑与 Redis 账本统计，答辩演示入口</sub> | GET `/api/admin/kafka/status` | admin 已登录 | `code=0` |
| TC-KAFKA-02 | 最近消费事件列表<br><sub>来自 Redis List，最多 20 条</sub> | GET `/api/admin/kafka/events` | 无 | `code=0` |
| TC-KAFKA-03 | 手动发布演示事件<br><sub>发布后应能在 events 列表里查到该条</sub> | POST `/api/admin/kafka/events` | Kafka 9092 在运行 | `code=0` |
| TC-KAFKA-04 | 重放解析消息<br><sub>重投 aies.parse.commands，验证死信补偿</sub> | POST `/api/admin/mq/submissions/{id}/replay-parse（id={{submissionId}}）` | 存在失败提交 | `code=0` |
| TC-KAFKA-05 | 重放评测消息<br><sub>重投 aies.eval.commands</sub> | POST `/api/admin/mq/submissions/{id}/replay-evaluation（id={{submissionId}}）` | 存在失败评测 | `code=0` |

## 10-文件

| 编号 | 用例 | 方法与路径 | 前置条件 | 期望 |
|---|---|---|---|---|
| TC-FILE-01 | 初始化分片上传<br><sub>返回 uploadId 与已有分片列表，支持断点续传</sub> | POST `/api/upload/init` | teacher 已登录 | `code=0` |
| TC-FILE-02 | 上传单个分片<br><sub>服务端边收边算 MD5</sub> | POST `/api/upload/chunk` | TC-FILE-01 已 init | `code=0` |
| TC-FILE-03 | 合并分片（完整）<br><sub>存在坏块时返回 badChunks 通知定向重传</sub> | POST `/api/upload/complete` | 全部分片已上传 | `code=0` |
| TC-FILE-04 | 损坏分片后合并（异常）<br><sub>演示用：破坏分片后 complete 应识别坏块</sub> | POST `/api/upload/corrupt-chunk` | 已有分片 | HTTP 200，业务码非 0 |

## 11-其他

| 编号 | 用例 | 方法与路径 | 前置条件 | 期望 |
|---|---|---|---|---|
| TC-MISC-01 | 健康检查<br><sub>部署自检入口</sub> | GET `/api/health` | 无 | `code=0` |
| TC-MISC-02 | 修改个人资料<br><sub>只能改本人</sub> | PUT `/api/profile` | student 已登录 | `code=0` |
| TC-MISC-03 | 行为埋点批量上报<br><sub>返回 accepted/duplicated/dropped/throttled 计数</sub> | POST `/api/behavior/batch` | 无 | `code=0` |
| TC-MISC-04 | 退出登录（必须最后执行）<br><sub>实测 204 空体，只校验状态码不解析 JSON。AT 进 Redis 黑名单后 adminToken 立即失效，所以排在最后</sub> | POST `/api/auth/logout` | 所有 admin 用例已跑完 | HTTP 204（只校验状态码） |

## 异步与性能关注点

1. **提交是异步的**：`POST /api/submissions` 成功只代表入队，解析与评测由 Kafka 消费完成。TC-SUB-02 必须轮询 `GET /api/submissions/{id}` 直到 `parseStatus` 稳定，不能立即断言分数。

2. **重复提交**：同一任务连续提交两次，应按版本号递增而不是覆盖，旧版本可追溯。

3. **消息不丢**：Kafka 重启后，未消费的消息应能继续被消费（`aies.parse.commands` 偏移量不丢）。

4. **死信补偿**：故意投递格式错误的文件，消息应进入 `.dlt` 主题，可通过 `replay-parse` 重放。

5. **搜索一致性**：提交完成后约 30 秒（索引轮询周期）搜索才可见，验证前需等待。

## 本轮实测发现的缺陷

**BUG-07　本地模式下提交详情接口 500（S-03）**

- 现象：`GET /api/submissions/{id}` 查任何一条存在且可见的提交都返回 `HTTP 500`、`code=50000`、`message=本地模式不支持签名URL`，学生查自己刚提交的记录同样复现。

- 根因：`SubmissionService.detail()` 第 271 行无条件调用 `fileStorage.presignedGetUrl(...)`，而 `LocalFileStorage.presignedGetUrl()` 直接抛 `BusinessException(50000)`。

- 影响：`FILESTORE_MODE=local`（本地开发与答辩演示的默认配置）下提交详情整页报错，S-03 用例必然失败；minio 模式不受影响。

- 建议：本地模式让 `downloadUrl` 返回 null 或降级为已有的同源流式下载地址 `/api/submissions/{id}/download/stream`，不要直接抛 500。

**BUG-08　学生查不了本人评价历史（权限点缺失，E-04）**

- 现象：`GET /api/evaluations/{id}/history` 学生调用返回 `403 / 40301`，即使查的是自己的评价。

- 根因：控制器注释写「STUDENT限本人」，但 `sys_role_permission` 里 STUDENT 的权限集只有 `auth:logout / evaluation:view / report:view / report:view:student / submission:upload / submission:view / task:view / user:me`，没有 `evaluation:history:view`，`@PreAuthorize` 直接拦掉。

- 影响：学生在评价详情里看不到「AI 分 vs 复核分」的历史版本对比，UC-25 对该角色不可用。

- 建议：给 STUDENT 补 `evaluation:history:view` 权限点（服务层已按本人收敛，放开不会有越权风险）。

**BUG-09　全文检索第一页恒为空结果（已修复）**

- 现象：`GET /api/search?q=任务` 无论 `type` 传 all/task/空都返回 `total=0`，但 ES 里 `aies_search` 有 21 条文档，直接对 ES 查 `match title=任务` 能命中 5 条。

- 根因：`EsSearchGateway.search()` 无条件 `.searchAfter(searchAfter)`，第一页 `decodeCursor(null)` 给的是空列表，客户端序列化成 `"search_after": []`，ES 报 `illegal_argument_exception: Values must contains at least one value`；异常被 `EsSearchService` 的 catch 捕获后**静默降级为空结果**，前端只看到 0 条，连报错都没有。

- 修法：只有游标非空时才调用 `searchAfter`。修复后实测 admin 搜「任务」`total=5`，`type=task` 收敛到 3 条，学生视角 2 条（权限过滤生效），`size=2` 连翻两页无重复，日志零降级告警。

**数据说明：提交 9 的文件不在本地 storage**

- `GET /api/submissions/9/download/stream` 返回 `404/40400`，但同一 id 的详情能过归属校验，说明 DB 有记录、`./storage` 下缺物理文件（组员导入的 sql 只带数据不带文件）。

- 这不是代码缺陷。跑 TC-SUB-08 前请先用 TC-SUB-01 真上传一份文件。

**观察：参数校验发生在权限校验之前**

- 学生越权 `POST /api/tasks` 时，如果 body 只给 1 个指标，会先拿到 `400/30000「评价指标至少2项」` 而不是 `403`。

- 这不算缺陷（Spring 参数绑定先于方法调用），但写越权用例必须传**合法 body**才能测到权限，TC-RBAC-03 已按此修正。
