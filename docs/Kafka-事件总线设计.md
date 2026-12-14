# 架构决策记录：异步链路统一采用 Kafka

> 本文记录异步链路为什么统一用 Kafka，以及主题划分、可靠性、监控与装配的设计口径，
> 用于答辩时回答「命令和事件为什么要放在同一个消息中间件」「lag 是怎么算出来的」这类追问。

## 1. 背景与问题

系统里有两类异步需求，如果不统一承载，很容易演化成两套口径：

```
命令链（UC-16 解析 / UC-20 评价）
  Topic → 固定 Worker 消费组 → 推进业务状态 → 失败进死信主题
领域事件总线
  Topic → 事件账本消费组 → Redis 账本 → 可多订阅、可重放
```

若二者各用一套中间件，会出现：

1. **运维成本**：本机与服务器要多跑一个中间件容器，端口、凭据、健康检查各一套；
2. **口径不一致**：命令链按「待消费条数」监控、事件链按 Redis 计数器，失败分别落两套死信；
3. **教学定位**：分区、offset、消费组这些 Kafka 核心概念，只有在单一链路上才讲得透；
4. **依赖冗余**：两套客户端并存，序列化、确认、重试各写一份。

## 2. 决策

> **异步链路统一由 Kafka 承载：命令主题、领域事件主题、死信主题共用一个 broker，
> 统一重试、死信、幂等与监控口径。**

Kafka 同时擅长「命令」与「事件」两类语义，区别只在主题与消费组：命令主题由固定 Worker 组消费并推进业务状态，事件主题由事件账本组消费、可多订阅、可重放。二者共用同一套 `KafkaTemplate` / `@KafkaListener` / `CommonErrorHandler`。

统一后**不改业务状态机**：`ParseWorker`、`EvaluationWorker` 原有的 `onMessage` 逻辑与既有单测全部保留，只在前面加一层 Kafka 监听入口负责手动 ack。

## 3. 主题与分区

| 主题 | 分区 | 消费组 | 生产者 | 消费者 |
|---|---|---|---|---|
| `aies.parse.commands` | 3 | `aies-parse-worker-group` | SubmissionService / 补偿 / 重放 | ParseWorker |
| `aies.parse.commands.dlt` | 3 | — | 全局错误处理器 | 人工排查 |
| `aies.eval.commands` | 3 | `aies-eval-worker-group` | ParseWorker / 重评 / 补偿 / 重放 | EvaluationWorker |
| `aies.eval.commands.dlt` | 3 | — | 全局错误处理器 | 人工排查 |
| `aies.submission.events` | 3 | `aies-event-group` | KafkaEventProducer | KafkaEventConsumer |
| `aies.submission.events.dlt` | 3 | — | 全局错误处理器 | 人工排查 |

- 分区数 3：单 broker 也能演示「按 key 哈希到不同分区」，`concurrency=2/1` 可并行消费
- **key = `submissionId`**：同一提交的命令/事件稳定落在同一分区，分区内保序
- 主题由 `KafkaTopicConfig` 的 `NewTopic` Bean 声明，`spring.kafka.admin.auto-create=true` +
  `ApplicationRunner` 调 `KafkaAdmin.initialize()` 双保险创建

## 4. 可靠性设计

**生产端**

- `acks=all` + `enable.idempotence=true`：重试不产生重复写入
- `MqCommandPublisher.sendParse/sendEval` 统一封装 topic 与 key，异步 `whenComplete` 记录 partition/offset 或失败原因
- 所有投递都在事务 `afterCommit` 之后；发送失败只记日志、状态留 `PENDING`，由补偿扫描 / 管理端重放恢复

**消费端**

- `AckMode.MANUAL_IMMEDIATE`：处理成功才 `ack.acknowledge()`
- 业务异常由 Worker 内部收敛为 `FAILED` 落库后正常 ack；未捕获异常不 ack
- `DefaultErrorHandler(FixedBackOff(1000L, 2))` 固定退避重试 2 次
- `DeadLetterPublishingRecoverer` 把最终失败记录写入 `record.topic() + ".dlt"`，保留现场
- 幂等：`MqProcessingGuard` 基于 Redis `SET NX PX` 单飞锁 + Worker 状态幂等，兜住「至少一次投递」

## 5. 监控口径：consumer lag

Kafka 没有「队列深度」这种现成指标，`KafkaQueueMetrics` 用原生 `AdminClient` 换算：

- 主主题：`Σ end offset − Σ 该消费组 committed offset` = consumer lag = 待消费
- 死信主题（无消费组）：`Σ end offset` = 死信条数
- 消费者数：`describeConsumerGroups(groupId).members().size()`
- 每次调用 3 秒超时、完整兜底；broker 不可用返回 `available=false`，`/api/admin/mq/status` 仍返回数据库侧流水

`MqAlertMonitor` 定时巡检：主主题 lag > 100、死信 ≥ 1、或 broker 不可达时告警，状态变化才输出日志。

## 6. 配置项

| 变量 | 默认值 | 说明 |
|---|---|---|
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | 容器内为 `kafka:9092`；集群扩容只改这一项 |
| `KAFKA_ENABLED` | `true` | 仅作为状态接口展示字段，异步链不可关闭 |
| `KAFKA_CONSUMER_GROUP` | `aies-event-group` | 事件总线消费组 |
| `KAFKA_TOPIC` / `KAFKA_DLT_TOPIC` | `aies.submission.events` / `.dlt` | 事件主题与死信主题 |
| `aies.kafka.idempotent-lock-seconds` | `300` | 同一 eventId 的 Redis 幂等锁有效期 |

## 7. 装配方式

事件总线最初用 `@ConditionalOnProperty(aies.kafka.enabled=true)` 默认关闭，避免依赖缺失时启动失败。
现在 **Kafka 是主链路，不可关闭**：所有 Kafka Bean 去掉条件装配，`aies.kafka.enabled` 默认改为 `true`
（仅作为状态接口的展示字段保留）。

## 8. 验证

- `mvn package` BUILD SUCCESS；`mvn test` **394 个测试全部通过**（含 EmbeddedKafka 端到端契约测试）
- `checkstyle:check` 0 violation
- 实机：`/api/health=200`、`/actuator/health=UP`，`aies.*.commands` / `.events` / `.dlt` 六个主题就绪
- 端到端：发布事件 → `@KafkaListener` 消费 → Redis 账本 → `/api/admin/kafka/status` 指标递增

## 9. 可扩展点（答辩收尾）

- 审计服务订阅同一事件主题写审计日志，不侵入主业务
- 数据大屏订阅事件做实时动态，替代轮询
- 事件重放：Kafka 保留日志，改 offset 可重建 `aies:kafka:*` 账本
- 多 Broker 集群只需改 `KAFKA_BOOTSTRAP_SERVERS`，分区数可扩容
