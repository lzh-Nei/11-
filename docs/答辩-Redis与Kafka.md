# 课程答辩材料：Redis 与 Kafka 部分

> 项目：大学生软件实训教学 AI 检查评价系统（AIES），分支 `feature/QQ`
> 后端根目录：`backend/`（`com.aies` 包），配置：`backend/src/main/resources/application.yml`
> 依赖清单：`backend/pom.xml`；本文行号均指当前工作副本

## 0. 现状核查结论（先说清楚，答辩防追问）

| 项 | 核查结果 | 本次动作 |
|---|---|---|
| Redis | **原本就很完善**，全仓 20+ 处使用，覆盖验证码、限流、Token、缓存、分布式锁 6 大场景 | 未改动业务代码，补齐了"可演示/可讲解"的 Kafka 联动账本与本文档 |
| Kafka | **原本完全没有**（全仓库 `kafka` 关键字 0 命中），原异步队列是 **RabbitMQ / Spring AMQP** | 新增完整 Kafka 事件总线：依赖、配置、主题、生产者、消费者、死信、HTTP 接口、业务接入点 |
| 两者关系 | RabbitMQ 承载"解析/评价**命令消息**"（长任务、状态机、DLQ 重放）；Kafka 承载"已发生的**领域事件**"（可重复订阅、可回放、分区有序） | 加法式接入，默认关闭，不破坏原有链路 |

> 关键设计：所有 Kafka 组件都带 `@ConditionalOnProperty(prefix="aies.kafka", name="enabled", havingValue="true")`，
> 且 `spring.kafka.admin.auto-create=false`。所以**没装 Kafka 也能直接在 IDEA 里启动项目**；
> 答辩演示时设 `KAFKA_ENABLED=true` 才装配。

---

## 1. 定位代码（老师要求 ①）

### 1.1 Redis 的 6 个落地点

| # | 场景 | 文件（`backend/src/main/java/com/aies/` 下） | 关键方法/行 | 主要 Redis 操作 |
|---|---|---|---|---|
| 1 | 图形验证码 | `service/CaptchaService.java:27` | `generate()` :49、`verify()` :72 | `SETEX auth:captcha:{id}`；**Lua 比对即删** `VERIFY_AND_CONSUME` :36 |
| 2 | 邮箱验证码 + 频控 | `service/EmailCodeService.java:37` | `send()` :64、`verify()` :116 | `SETNX email:send:{email}` 60s 冷却；Lua 计数 `email:hour:{email}`；错 5 次删码 |
| 3 | 限流 | `common/RateLimiter.java:19` | `tryAcquire()` :42、`increment()` :53 | **Lua 原子 `INCR`+首次 `EXPIRE`** `INCR_WITH_TTL` :22 |
| 4 | Token 会话 | `security/JwtService.java:35` | `issueTokens()` :72、`rotateRefreshToken()` :125、`revokeAllRefreshTokens()` :139 | `auth:rt:token:{token}`(7d)、`auth:rt:user:{uid}`(Set)、`auth:at:bl:{jti}`(黑名单，TTL=AT 剩余有效期) |
| 5 | 权限/报表缓存 | `security/JwtAuthenticationFilter.java:31`、`service/ReportQueryService.java:53` | `loadPermissions()`、`cached()`、`refresh()` :103、`evictAll()` :109、`onCacheEvict()` :124 | `auth:perm:{uid}`(Set, 30min)、`report:overview:{scope}:{uid}`(10min)；`@TransactionalEventListener(AFTER_COMMIT)` 主动失效 |
| 6 | 分布式单飞锁 | `service/MqProcessingGuard.java:23` | `tryLock()` :33、`unlock()` :46 | `SETNX aies:mq:lock:{key}` + **Lua 比对 token 再 DEL**；Redis 故障降级无锁 |

配套：`common/ReportCacheEvictEvent.java`（事件解耦，跨领域失效）、`service/AdminRbacService.java`（权限变更后删 `auth:perm`）。

### 1.2 Kafka 新增代码（本次完善）

| 层次 | 文件 | 定位 | 职责 |
|---|---|---|---|
| 依赖 | `pom.xml:137`、`:141` | `spring-kafka` / `spring-kafka-test` | 版本由 Spring Boot 3.2.5 BOM 管理（Spring Kafka 3.1.x） |
| 配置 | `application.yml:43-70`、`117-124` | `spring.kafka.*` / `aies.kafka.*` | bootstrap、序列化、acks、消费者组、手动 ack、主题开关 |
| 主题/容错 | `config/KafkaTopicConfig.java:41` | `submissionEventTopic()` :44、`:49`、`kafkaTopicInitializer()` :57、`kafkaCommonErrorHandler()` :73 | 3 分区主题 + 死信主题；显式建主题；`DefaultErrorHandler`(重试 2 次/1s) + `DeadLetterPublishingRecoverer` |
| 消息契约 | `model/SubmissionEvent.java:27` | record 7 字段 | eventId / submissionId / eventType / studentId / taskId / occurredAt / traceId |
| 生产者 | `service/KafkaEventProducer.java:29` | `publish()` :42 | `KafkaTemplate.send(topic, key, event)` + 异步回调记 partition/offset |
| 消费者 | `service/KafkaEventConsumer.java:31` | `@KafkaListener` :39、`onMessage()` :42 | 手动 ack、Redis 单飞锁幂等、失败抛异常交错误处理器 |
| Redis 账本 | `service/KafkaEventStore.java:37` | `recordConsumed()` :57、`stats()` :100、`recentEvents()` :118 | 消费明细/最近 20 条/4 个原子计数写回 Redis |
| HTTP 接口 | `controller/KafkaEventController.java:34` | `/api/admin/kafka/**` | status / events / events/{id} / publish |
| 业务接入 | `service/SubmissionService.java:354` | `publishKafkaEvent()` | 事务 `afterCommit` 后发布 `SUBMITTED` 事件（旁路、非阻断），调用点 :177、:335 |

### 1.3 数据/消息流（答辩可画在黑板上）

```
上传提交 → MySQL 落库(PENDING)
   ├─ 事务提交后 → RabbitTemplate → aies.parse.exchange → ParseWorker → EvalWorker（原有）
   └─ 事务提交后 → KafkaTemplate.send(key=submissionId)
                     → aies.submission.events (3 分区)
                     → @KafkaListener(aies-event-group, 手动 ack)
                     → Redis 单飞锁去重 → Redis 账本(aies:kafka:*)
                     → 失败重试 2 次 → aies.submission.events.dlt
```

---

## 2. 使用了什么框架（老师要求 ②）

| 框架/组件 | 版本来源 | 在本部分的角色 |
|---|---|---|
| **Spring Boot 3.2.5** | `pom.xml:9-12` | 自动配置 + 条件装配（`@ConditionalOnProperty`）+ BOM 统一版本 |
| **Spring Data Redis**（`spring-boot-starter-data-redis`，`pom.xml:124`） | Boot BOM | 提供 `StringRedisTemplate` / `RedisTemplate` |
| **Lettuce** | 由 starter 传递 | Redis 连接池客户端（yml `spring.data.redis.lettuce.pool`） |
| **Redis Lua 脚本** / `DefaultRedisScript` | Spring Data Redis | 原子计数、`GET`+`DEL` 比对即删、比对 token 解锁 |
| **Spring Kafka 3.1.x**（`pom.xml:137`） | Boot BOM | `KafkaTemplate`、`@KafkaListener`、`KafkaAdmin`、`NewTopic`、`DeadLetterPublishingRecoverer`、`DefaultErrorHandler` |
| **Apache Kafka 3.7.2**（KRaft 模式） | 本地绿色版 | Broker，端口 9092，无 ZooKeeper |
| **Jackson** | Boot BOM | `JsonSerializer` / `JsonDeserializer` 事件序列化；缓存对象 JSON 存取 |
| **Spring Security** | `pom.xml` | `@PreAuthorize("hasAuthority('system:config')")` 保护 Kafka 接口；JWT 过滤器链用 Redis 黑名单 |
| Spring AMQP / RabbitMQ（`pom.xml:130`） | 原有 | 对照组：命令消息与 DLQ，便于讲"为什么两种 MQ 并存" |
| Spring Transaction / `@TransactionalEventListener` | 原有 | `AFTER_COMMIT` 缓存失效、消息投递 |

一句话答法：**"Redis 用 Spring Data Redis + Lettuce，靠 StringRedisTemplate 和 Lua 脚本保证原子性；Kafka 用 Spring Kafka 的 KafkaTemplate 与 @KafkaListener，配合手动 ack、错误处理器和死信主题；整体由 Spring Boot 3.2.5 的条件装配串起来。"**

---

## 3. 接口（老师要求 ③）

### 3.1 新增的 Kafka HTTP 接口（`/api/admin/kafka`，需 `system:config` 权限）

| 方法 | 路径 | 作用 | 返回要点 |
|---|---|---|---|
| GET | `/api/admin/kafka/status` | 事件总线状态 | enabled、framework、bootstrapServers、topic、dltTopic、consumerGroup、ackMode、redisKeyCount、stats |
| POST | `/api/admin/kafka/events?submissionId=1&studentId=2&taskId=3&eventType=DEMO` | 手动发布一条演示事件 | eventId、key、topic、eventType |
| GET | `/api/admin/kafka/events` | 最近 20 条消费事件（来自 Redis List） | partition / offset / eventId / result |
| GET | `/api/admin/kafka/events/{eventId}` | 单条事件明细（Redis String） | 事件 JSON |

### 3.2 Redis 相关的既有 HTTP 接口（说明"Redis 在哪被调用"）

| 路径 | 触发的 Redis 动作 |
|---|---|
| `GET /api/auth/captcha`、`POST /api/auth/login` | 生成/校验图形验证码、登录限流、签发 RT、权限集缓存 |
| `POST /api/auth/email-code`、`POST /api/auth/login/email` | 邮箱验证码、冷却/小时上限 |
| `POST /api/auth/refresh`、`POST /api/auth/logout` | RT 旋转、AT 黑名单 |
| `GET /api/reports/overview`、`/overview/me`、`POST /api/reports/refresh` | 报表缓存读、TTL 兜底、强制失效 |
| `GET /api/admin/mq/status` | 队列监控（对照 RabbitMQ 侧） |
| `GET /actuator/health` | Redis 健康探针（Lettuce） |

### 3.3 框架级 API / 内部接口（讲"接口"时不要只讲 HTTP）

- **Redis 侧**：`StringRedisTemplate.opsForValue()`（set / setIfAbsent / get / increment）、`opsForSet()`（add / members）、`opsForList()`（leftPush / trim / range）、`redis.execute(DefaultRedisScript, keys, args)`（Lua）、`redis.expire/delete/keys`
- **Kafka 侧**：`KafkaTemplate.send(topic, key, value)` → `CompletableFuture<SendResult>`；`@KafkaListener(topics, groupId)` + `Acknowledgment.acknowledge()`；`KafkaAdmin.initialize()`；`CommonErrorHandler`
- **组合接口**：`MqProcessingGuard.tryLock/unlock`（Redis 单飞锁）同时被 RabbitMQ worker 和 Kafka consumer 复用 —— 这是两个中间件"接口层"的交汇点

### 3.4 Kafka 消息契约

- Topic：`aies.submission.events`（3 分区，副本 1）；DLT：`aies.submission.events.dlt`
- Key：`submissionId`（同提交落同分区保序）；Value：JSON `SubmissionEvent`
- 消费者组：`aies-event-group`；`auto-offset-reset=earliest`、`enable-auto-commit=false`、`ack-mode=manual_immediate`

---

## 4. 技术栈（老师要求 ④）

| 组件 | 版本 / 端口 | 配置位置 | 说明 |
|---|---|---|---|
| Java | 17 | `pom.xml:19` | JDK 17.0.4.1（IDEA 已注册） |
| Spring Boot | 3.2.5 | `pom.xml:9` | 含 Spring Framework 6.1 |
| Redis | 5.0.14.1（本机绿色版）/ 项目标准 7 | 6379，`application.yml:72-81` | Lettuce 连接池 max-active=8 |
| Kafka | 3.7.2（KRaft 单节点） | 9092，`application.yml:45` | 无 ZooKeeper |
| Spring Kafka | 3.1.x（BOM） | `pom.xml:137` | kafka-clients 3.6.x |
| MySQL | 8.0.42 | 3306 | Flyway V1~V6 迁移 |
| RabbitMQ | 3.13.7 + Erlang OTP 26 | 5672 | 原有命令消息队列（对照组） |
| 前端 | Vue 3 + TS + Vite | 5173 | 代理 `/api` → 8080 |
| 后端 | Spring Boot | 8080 | IDEA 运行 `AiesApplication` |

### 4.1 Redis Key 规范（背下来很加分）

| Key | 类型 | TTL | 用途 |
|---|---|---|---|
| `auth:captcha:{captchaId}` | String | 300s | 图形验证码，Lua 比对即删 |
| `auth:emailcode:{username}:{scene}` | String | 300s | 邮箱验证码 |
| `auth:emailcode:attempts:*` | String(计数) | 300s | 错次≥5 作废 |
| `email:send:{email}` | String | 60s | 重发冷却（SETNX） |
| `email:hour:{email}` | String(计数) | 3600s | 每小时 5 条 |
| `auth:limit:captcha:{ip}` / `auth:limit:login:{ip}` | String(计数) | 60s | 20/min、10/min 限流 |
| `auth:rt:token:{token}` | String | 7d | 刷新令牌 → userId |
| `auth:rt:user:{userId}` | Set | 7d | 改密后批量作废 RT |
| `auth:at:bl:{jti}` | String | AT 剩余有效期 | 登出黑名单 |
| `auth:perm:{userId}` | Set | 30min | 权限集缓存，回源五表 RBAC |
| `report:overview:{scope}:{userId}` | String(JSON) | 10min | 报表四图缓存 |
| `aies:mq:lock:{key}` | String(token) | 业务设定 | 消费单飞锁（RabbitMQ + Kafka 共用） |
| `aies:kafka:event:{eventId}` | String(JSON) | 24h | Kafka 消费明细 |
| `aies:kafka:recent` | List | 保留 20 条 | 最近事件 |
| `aies:kafka:stat:{published\|consumed\|duplicate\|failed}` | String(计数) | 永久 | 原子 INCR 统计 |

### 4.2 可靠性设计（技术栈的深度部分）

- **原子性**：限流/计数/消费验证码/解锁全部用 Lua，避免 `INCR` 成功但 `EXPIRE` 未执行导致键永不过期
- **缓存一致性**：报表缓存 TTL 10min 兜底 + `@TransactionalEventListener(AFTER_COMMIT)` 主动失效，避免"删缓存但事务回滚→旧值回填"
- **Kafka 不丢**：`acks=all` + `enable.idempotence=true` + `retries=3`；手动 ack，业务成功才提交位点
- **Kafka 不重**：至少一次投递的重复由 Redis 单飞锁（`SETNX` + Lua 比对 token 解锁）去重
- **Kafka 失败兜底**：`DefaultErrorHandler(FixedBackOff(1000, 2))` 重试 2 次 → `DeadLetterPublishingRecoverer` 写死信主题
- **旁路隔离**：Kafka 发送失败只记日志，不影响提交接口；未启用时全部 Bean 不装配

---

## 5. 答辩演示脚本（约 3 分钟）

1. **定位**（30s）：打开 `service/CaptchaService.java:36` 的 Lua 脚本 → 讲"验证码一次性、原子"；再打开 `KafkaTopicConfig.java:39` 的条件装配 → 讲"加法式接入"
2. **框架**（30s）：`pom.xml:124/137` 两个 starter → "Spring Data Redis + Spring Kafka，由 Spring Boot 3.2.5 管理"
3. **接口**（60s）：浏览器/命令行调 `GET /api/admin/kafka/status` 看拓扑与统计 → `POST /api/admin/kafka/events?...` 发一条 → `GET /api/admin/kafka/events` 看 eventId / partition / offset / result=CONSUMED
4. **技术栈与联动**（60s）：`redis-cli` 执行 `KEYS aies:kafka:*` 展示 Redis 账本 → 讲"Kafka 至少一次投递 + Redis 单飞锁幂等" → 补一句 RabbitMQ 与 Kafka 的职责分工

现场命令（Git Bash，实测可用；需先经图形验证码登录取 token）：

```bash
BASE=http://localhost:8080
REDIS=/c/aies-runtime/redis/redis-cli.exe

# 1) 图形验证码 → Redis 读码 → 登录拿 accessToken（顺带演示 Redis 验证码场景）
curl -s -c cookies.txt "$BASE/api/auth/captcha" -o captcha.json
CID=$(python -c "import json;print(json.load(open('captcha.json'))['data']['captchaId'])")
CODE=$($REDIS -h 127.0.0.1 -p 6379 get "auth:captcha:$CID")
curl -s -X POST "$BASE/api/auth/login" -H "Content-Type: application/json" \
  -d "{\"username\":\"admin\",\"password\":\"Passw0rd\",\"captchaId\":\"$CID\",\"captchaCode\":\"$CODE\"}" -o login.json
TOKEN=$(python -c "import json;print(json.load(open('login.json'))['data']['accessToken'])")

# 2) Kafka 接口三连
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/admin/kafka/status"
curl -s -X POST -H "Authorization: Bearer $TOKEN" \
  "$BASE/api/admin/kafka/events?submissionId=1&studentId=2&taskId=3&eventType=DEMO"
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/admin/kafka/events"

# 3) Redis 侧观察账本
$REDIS -h 127.0.0.1 -p 6379 KEYS "aies:kafka:*"
$REDIS -h 127.0.0.1 -p 6379 LRANGE aies:kafka:recent 0 4
```

**实测输出（2026-12-12）**：`status` 返回 `enabled=true / topic=aies.submission.events / consumerGroup=aies-event-group`；
发布返回 `eventId=b5f20556…`；约 200ms 后 `events` 返回 `partition=0, offset=0, result=CONSUMED`；
`stats` 从 `published=0,consumed=0` 变为 `published=1,consumed=1`，Redis 出现
`aies:kafka:recent`、`aies:kafka:event:{eventId}`、`aies:kafka:stat:*` 共 4 个键。
Broker 侧 `TopicCommand --list` 可见 `aies.submission.events` 与 `aies.submission.events.dlt`。

---

## 6. 高频追问 Q&A

**Q：项目不是用 RabbitMQ 吗，为什么讲 Kafka？**
A：原有解析/评价异步链确实是 RabbitMQ（Spring AMQP），负责"命令/任务"；本次补的是 Kafka **领域事件总线**，负责"事实广播"，支持多消费者订阅与回放，两者职责不同、并存不冲突。Kafka 默认关闭，答辩时开启演示。

**Q：Redis 挂了会怎样？**
A：分场景降级——`MqProcessingGuard` 捕获异常后降级无锁执行（优先可用性）；报表缓存回源 DB；验证码/登录/Token 依赖 Redis 属强依赖，所以 `/actuator/health` 有 Redis 探针，运维可即时发现。

**Q：Kafka 怎么保证不重复消费？**
A：Kafka 本身是"至少一次"，业务层用 Redis 单飞锁按 `eventId` 去重（`SETNX` + Lua 比对 token 解锁），锁 TTL 自动释放；同时 `enable.idempotence=true` 保证生产侧不重复写入。

**Q：为什么用 StringRedisTemplate 而不用 @Cacheable？**
A：key/TTL 需要精细控制、且要跑 Lua 原子脚本与 Set/List 结构；`StringRedisTemplate` 更直接。报表缓存仍采用"TTL 10min + AFTER_COMMIT 主动失效"的双保险，等价于缓存抽象的失效语义但可控性更强。

**Q：Kafka 主题怎么创建、消息失败去哪？**
A：`NewTopic` Bean 声明 3 分区，启用时由 `ApplicationRunner` 调 `KafkaAdmin.initialize()` 显式建；消费失败重试 2 次后由 `DeadLetterPublishingRecoverer` 投到 `aies.submission.events.dlt`（Kafka 无原生 DLQ，靠错误处理器实现）。

---

## 7. 本地运行与验证

1. 双击项目根目录 `start-aies.bat`：拉起 Redis(6379)、RabbitMQ(5672)、前端(5173)
2. 双击 `start-kafka.bat`：KRaft 单节点 Kafka(9092/9093)，首次运行自动 format 存储
   - 该脚本绕开 Kafka 3.7.2 官方 Windows bat 的缺陷：官方 bat 把 119 个 jar 逐个拼进
     CLASSPATH，会触发"输入行太长"；这里改用 Java 通配 classpath `-cp "libs/*"`
3. IDEA 运行：顶部运行配置直接选 **"AIES 启动 (含 Kafka)"**（已预置 `KAFKA_ENABLED=true`）；
   平时用 "AIES 启动 (AiesApplication)" 即为关闭态。
   也可手动在运行配置环境变量里加 `KAFKA_ENABLED=true`，或用启动参数 `--aies.kafka.enabled=true`
4. 观察日志 `Kafka 主题初始化完成`、`Kafka事件已发布`、`Kafka事件已消费`，再调第 5 节的三个接口

> 不设 `KAFKA_ENABLED` 时实测同样可启动：`/api/health=200`、`/actuator/health={"status":"UP"}`、
> 日志无 Kafka 报错、`/api/admin/kafka/status` 返回 401（组件未装配）。即"答辩开启、平时关闭"。

**已通过的验证口径**

| 命令 | 结果 |
|---|---|
| `mvn -B -DskipTests package` | BUILD SUCCESS（新 jar `target/aies-server-1.0.0.jar`） |
| `mvn -B test` | **359 tests, 0 failures, 0 errors**（含新增 `KafkaEventFlowTest`） |
| `mvn -B -q checkstyle:check` | 0 violation（含测试源码） |
| `mvn -Dtest=KafkaEventFlowTest test` | PASS（EmbeddedKafka 真实 broker 验证 JSON 契约与 key 分区语义） |
| 关闭态启动 + 健康检查 | 8080 正常，actuator UP |
| 开启态端到端 | 发布 → `@KafkaListener` 消费 → Redis 账本 → 三个 HTTP 接口，全通 |

---

## 附录 A：本次改动文件清单

**新增**
- `backend/src/main/java/com/aies/config/KafkaTopicConfig.java`
- `backend/src/main/java/com/aies/model/SubmissionEvent.java`
- `backend/src/main/java/com/aies/service/KafkaEventProducer.java`
- `backend/src/main/java/com/aies/service/KafkaEventConsumer.java`
- `backend/src/main/java/com/aies/service/KafkaEventStore.java`
- `backend/src/main/java/com/aies/controller/KafkaEventController.java`
- `backend/src/test/java/com/aies/kafka/KafkaEventFlowTest.java`
- `start-kafka.bat`、`docs/答辩-Redis与Kafka.md`

**修改**
- `backend/pom.xml`：加 `spring-kafka` / `spring-kafka-test`
- `backend/src/main/resources/application.yml`：加 `spring.kafka.*` 与 `aies.kafka.*`
- `backend/src/main/java/com/aies/service/SubmissionService.java`：`afterCommit` 后旁路发布 `SUBMITTED` 事件（可选注入，不影响既有单测）
- `.env.example`：加 Kafka 相关环境变量注释

**未改动**：任何 Redis 业务代码、任何 RabbitMQ 代码、任何 Flyway 迁移与前端代码。
