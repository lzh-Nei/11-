# 课程答辩材料：Redis 与 Kafka 部分

> 项目：大学生软件实训教学 AI 检查评价系统（AIES），个人分支 `feature/Frank110104`（基于 `feature/QQ`）
> 后端根目录：`backend/`（`com.aies` 包），配置：`backend/src/main/resources/application.yml`
> 依赖清单：`backend/pom.xml`。本文行号指当前工作副本，答辩时以文件内类名为准

## 0. 现状核查结论（先说清楚，答辩防追问）

| 部分 | 结论 |
|---|---|
| **Redis** | 原项目已实现完整，覆盖验证码、限流、JWT、报表缓存、消费幂等 6 大场景，**业务代码未改动** |
| **Kafka** | 本次把原 **RabbitMQ / Spring AMQP** 的解析/评价命令链**整体迁移到 Kafka**，并保留原有领域事件总线；现已**移除 `spring-boot-starter-amqp` 依赖与 `RabbitConfig` 类**，全项目异步消息 100% 走 Kafka |

一句话：**命令主题驱动 Worker 干活，事件主题广播已发生的事实，Redis 负责幂等与观测。**

## 1. 老师四项要求速查

| 要求 | 答案一句话 | 详见 |
|---|---|---|
| 定位代码 | Redis 在 `CaptchaService` / `RateLimiter` / `JwtService` 等；Kafka 在 `KafkaTopicConfig` / `MqCommandPublisher` / 两个 Worker / `KafkaEvent*` | 第 2 节 |
| 使用框架 | Spring Boot 3.2.5 + Spring Data Redis（Lettuce、StringRedisTemplate、Lua）+ Spring Kafka（KafkaTemplate、@KafkaListener） | 第 3 节 |
| 接口 | 4 个事件总线接口 + 3 个 MQ 监控/重放接口，均需 `system:config` 权限 | 第 4 节 |
| 技术栈 | Java 17 / Kafka 3.7.2 KRaft / Redis 5 / MySQL 8 / Vue 3，含主题与 Key 规范 | 第 5 节 |

## 2. 定位代码

### 2.1 Redis 侧（6 个落地点，均为原项目代码）

| # | 场景 | 文件（行号为类声明处） | 关键方法 / Key |
|---|---|---|---|
| 1 | 图形验证码（Lua 比对即删） | `service/CaptchaService.java:27` | `generate` / `verify`，`auth:captcha:{id}` |
| 2 | 邮箱验证码 | `service/EmailCodeService.java:37` | `auth:email:code:{email}` |
| 3 | 接口限流（Lua 原子 INCR+EXPIRE） | `common/RateLimiter.java:19` | `tryAcquire`，`rate:{dim}:{id}` |
| 4 | 刷新令牌与黑名单 | `security/JwtService.java:35`、`security/JwtAuthenticationFilter.java:31` | `auth:refresh:{userId}`、`auth:blacklist:{jti}` |
| 5 | 报表/权限缓存（事务提交后失效） | `service/ReportQueryService.java:53` | `cache:report:{taskId}:{hash}` |
| 6 | 消费单飞锁（命令 Worker 与事件消费者共用） | `service/MqProcessingGuard.java:23` | `SET NX PX`，`mq:guard:{id}` |

### 2.2 Kafka 侧（本次迁移与新增）

| 角色 | 文件 | 关键内容 |
|---|---|---|
| 拓扑与可靠性 | `config/KafkaTopicConfig.java:38` | 6 个 `NewTopic`、全局 `CommonErrorHandler`（重试 2 次 → `.dlt`）、主题初始化 Runner |
| 命令投递 | `service/MqCommandPublisher.java:25` | `sendParse` / `sendEval`，key = `submissionId` |
| 解析 Worker | `service/ParseWorker.java:38` | `@KafkaListener(aies.parse.commands)` + 手动 ack，保留原状态机 |
| 评价 Worker | `service/EvaluationWorker.java:37` | `@KafkaListener(aies.eval.commands)` + 手动 ack |
| 事件生产者 | `service/KafkaEventProducer.java:27` | `publish`，`SUBMITTED` 事件 |
| 事件消费者 | `service/KafkaEventConsumer.java:15` | `@KafkaListener` + Redis 幂等 |
| 事件账本 | `service/KafkaEventStore.java:35` | 明细 / 最近 20 条 / 4 个计数器写 Redis |
| 事件接口 | `controller/KafkaEventController.java:32` | 4 个演示与运维接口 |
| 水位监控 | `service/KafkaQueueMetrics.java:32` | AdminClient 计算 consumer lag、活跃消费者数 |
| 监控服务 | `service/MqMonitorService.java:43` | `/api/admin/mq/status`，主题快照 + 数据库流水 |
| 积压告警 | `service/MqAlertMonitor.java:22` | 定时巡检、阈值告警、broker 不可用降级 |

业务接入点：`service/SubmissionService.java` 在事务 `afterCommit` 后同时发解析命令与领域事件；
补偿 `AsyncRecoveryService`、重放 `MqReplayService`、重评 `EvaluationCommandService` 全部改走 `MqCommandPublisher`。

### 2.3 数据流

```
学生提交 → MySQL(PENDING) → afterCommit ┬─ aies.parse.commands → ParseWorker → aies.eval.commands → EvaluationWorker
                                        └─ aies.submission.events → KafkaEventConsumer → Redis 账本
失败重试 2 次仍失败 → 原主题 + ".dlt" 死信主题
```

## 3. 使用框架

| 层次 | 选型 |
|---|---|
| 基础 | Spring Boot 3.2.5、Java 17、Maven |
| Redis | `spring-boot-starter-data-redis` → Lettuce 连接池、`StringRedisTemplate`；值统一 JSON 字符串，便于 `redis-cli` 直接排查 |
| 原子性 | `RedisTemplate.execute(RedisScript, keys, args)` 执行 Lua（限流、验证码比对即删） |
| Kafka | `spring-kafka`（`KafkaTemplate` / `@KafkaListener` / `KafkaAdmin` / `NewTopic`）；原生 `AdminClient` 读 lag |
| 序列化 | Jackson `JsonSerializer` / `JsonDeserializer`，开启 type headers，`trusted.packages=com.aies.model` |
| 权限 | Spring Security `@PreAuthorize("hasAuthority('system:config')")` |

**一句话答法**：「Redis 用 Spring Data Redis 的 StringRedisTemplate + Lua，Kafka 用 Spring Kafka 的 KafkaTemplate 与 @KafkaListener。」

## 4. 接口

### 4.1 Kafka 事件总线（`KafkaEventController`，需 `system:config`）

| 方法 | 路径 | 作用 |
|---|---|---|
| GET | `/api/admin/kafka/status` | 开关、broker、主题、消费组、ack 模式 + Redis 账本统计 |
| POST | `/api/admin/kafka/events?submissionId=&studentId=&taskId=&eventType=` | 手动发布一条演示事件，返回 `eventId` |
| GET | `/api/admin/kafka/events` | 最近 20 条消费明细（来自 Redis List） |
| GET | `/api/admin/kafka/events/{eventId}` | 单条事件明细 |

### 4.2 命令链监控与运维（`AdminController`）

| 方法 | 路径 | 作用 |
|---|---|---|
| GET | `/api/admin/mq/status` | 4 个主题的水位（consumer lag）、告警、数据库流水 |
| POST | `/api/admin/mq/submissions/{id}/replay-parse` | 重放解析命令 |
| POST | `/api/admin/mq/submissions/{id}/replay-evaluation` | 重放评价命令 |

### 4.3 消息契约

```json
// 命令：aies.parse.commands / aies.eval.commands
{ "submissionId": 42 }

// 事件：aies.submission.events
{ "eventId": "9f1c...", "submissionId": 42, "studentId": 7,
  "taskId": 3, "eventType": "SUBMITTED",
  "occurredAt": "2026-12-13T10:15:30+08:00", "traceId": "..." }
```

两类消息 key 都是 `submissionId`，保证同一提交分区内有序。

## 5. 技术栈

### 5.1 版本与端口

| 组件 | 版本 | 端口 |
|---|---|---|
| Java / Spring Boot | 17.0.4.1 / 3.2.5 | — |
| Kafka（KRaft 单节点） | 3.7.2 | 9092 |
| Redis | 5.0.14.1（本机）/ 7（compose） | 6379 |
| MySQL | 8.0 | 3306 |
| 后端 / 前端 | Spring Boot / Vue 3 + Vite | 8080 / 5173 |

### 5.2 Kafka 主题

| 主题 | 分区 | 消费组 | 用途 |
|---|---|---|---|
| `aies.parse.commands` | 3 | `aies-parse-worker-group` | 解析命令 |
| `aies.parse.commands.dlt` | 3 | — | 解析死信 |
| `aies.eval.commands` | 3 | `aies-eval-worker-group` | 评价命令 |
| `aies.eval.commands.dlt` | 3 | — | 评价死信 |
| `aies.submission.events` | 3 | `aies-event-group` | 领域事件 |
| `aies.submission.events.dlt` | 3 | — | 事件死信 |

### 5.3 Redis Key 规范

全部小写 + `:` 分层，前缀即业务域，动态段放末尾，**可过期 Key 必设 TTL**：

| Key | 类型 | TTL |
|---|---|---|
| `auth:captcha:{id}` / `auth:email:code:{email}` | String | 5 min |
| `rate:{dim}:{identity}` | String(计数) | 窗口时长 |
| `auth:refresh:{userId}` | String | 7 d |
| `auth:blacklist:{jti}` | String | token 剩余寿命 |
| `cache:report:{taskId}:{hash}` | String(JSON) | 10 min |
| `mq:guard:{messageId}` | String(token) | 单飞锁窗口 |
| `aies:kafka:event:{eventId}` | String(JSON) | 24 h |
| `aies:kafka:recent` | List | `LTRIM 0 19` 限长 |
| `aies:kafka:stat:{metric}` | String(计数) | 常驻 |

### 5.4 可靠性设计（答辩加分点）

- **生产端**：`acks=all` + `enable.idempotence=true`，发送带 UUID `eventId`，回调记录 partition/offset
- **顺序**：以 `submissionId` 为 key，同一提交稳定落在同一分区
- **消费端**：`AckMode.MANUAL_IMMEDIATE`，处理成功才 ack；失败由 `DefaultErrorHandler(FixedBackOff(1000, 2))` 重试 2 次，`DeadLetterPublishingRecoverer` 写入 `原主题 + .dlt`
- **幂等**：Kafka 只保证「至少一次」，重复投递由 `MqProcessingGuard` 的 Redis `SET NX PX` 单飞锁兜底
- **事务边界**：所有投递都在 `afterCommit` 之后，事务回滚不会误发消息
- **可观测**：消费明细写回 Redis，`/status` 不连 Kafka 也能出指标；监控用 consumer lag 替代 RabbitMQ 的 queue depth

## 6. 现场演示命令

```bash
# 1) 登录取 token（先 GET /api/auth/captcha，答案从 Redis 读）
REDIS=/c/aies-runtime/redis/redis-cli.exe
curl -s -c cookies.txt http://127.0.0.1:8080/api/auth/captcha -o captcha.json
cid=$(python -c "import json;print(json.load(open('captcha.json'))['data']['captchaId'])")
code=$("$REDIS" -h 127.0.0.1 -p 6379 get "auth:captcha:$cid")
curl -s -X POST http://127.0.0.1:8080/api/auth/login -H "Content-Type: application/json" \
  -d "{\"username\":\"admin\",\"password\":\"Passw0rd\",\"captchaId\":\"$cid\",\"captchaCode\":\"$code\"}" -o login.json
TOKEN=$(python -c "import json;print(json.load(open('login.json'))['data']['accessToken'])")

# 2) 发布 → 消费 → Redis 账本
curl -s -X POST -H "Authorization: Bearer $TOKEN" \
  "http://127.0.0.1:8080/api/admin/kafka/events?submissionId=42&studentId=7&taskId=3&eventType=DEMO"
curl -s -H "Authorization: Bearer $TOKEN" http://127.0.0.1:8080/api/admin/kafka/status
curl -s -H "Authorization: Bearer $TOKEN" http://127.0.0.1:8080/api/admin/mq/status

# 3) Redis 侧眼见为实
"$REDIS" -h 127.0.0.1 -p 6379 KEYS "aies:kafka:*"
"$REDIS" -h 127.0.0.1 -p 6379 MGET aies:kafka:stat:published aies:kafka:stat:consumed
```

## 7. 高频追问 Q&A

**Q：项目原来不是用 RabbitMQ 吗，为什么改成 Kafka？**
A：原解析/评价链是 RabbitMQ 的命令队列，事件总线另用 Kafka，两套中间件增加部署与运维成本。本次统一到 Kafka：命令主题 + 事件主题共用同一 broker，死信、重试、幂等、监控口径全部收敛，也便于课程里完整讲解 Kafka 的分区、offset、消费组与重放。

**Q：RabbitMQ 的队列深度怎么在 Kafka 里体现？**
A：Kafka 没有「待消费消息数」，`KafkaQueueMetrics` 用 `listOffsets(latest)` 减去 `listConsumerGroupOffsets` 得到 consumer lag 作为积压；死信主题没有消费组，直接以 end offset 之和计条数。

**Q：Kafka 会不会重复消费？**
A：会（至少一次投递）。所以用 Redis 单飞锁按 `eventId` / `submissionId` 去重，Worker 自身也做状态幂等（SUCCESS 直接跳过）。

**Q：消息发失败会不会影响提交？**
A：不会。投递在事务提交后旁路进行，失败只记日志，状态留 PENDING，由补偿扫描或管理端重放恢复。

**Q：为什么有些 Redis 数据结构没用上？**
A：项目用到的都是 String / List；Hash、Set、ZSet 适合用户资料、去重、排行榜，属于明确识别但未引入的扩展点，不是漏实现。

## 8. 本地运行与验证口径

1. 双击 `start-aies.bat`：拉起 Redis(6379)、Kafka(9092)、前端(5173)
2. IDEA 打开 `backend/`，运行配置选 **「AIES 启动 (AiesApplication)」**（或「含 Kafka」版，两者现在都启用 Kafka）
3. 浏览器 http://localhost:5173，`admin` / `Passw0rd` 登录
4. 验证口径：`mvn test` **359 个测试全部通过**、`checkstyle:check` 0 violation、`/actuator/health=UP`

> 详细设计取舍见 `docs/Kafka-事件总线设计.md`，逐字稿见 `docs/答辩-演示逐字稿.md`，
> Key 规范见 `docs/Redis-缓存与Key规范.md`，环境搭建见 `docs/本地开发环境搭建手册.md`。
