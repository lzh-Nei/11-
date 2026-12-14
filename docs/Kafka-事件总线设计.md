# 架构决策记录：异步链路统一迁移到 Kafka

> 本文记录「为什么把 RabbitMQ 全部替换成 Kafka」以及迁移后的主题、可靠性与监控设计，
> 用于答辩时回答「两套消息队列会不会重复造轮子」「为什么现在只剩 Kafka」这类追问。

## 1. 背景与问题

原项目有两条异步链，用了两套中间件：

```
UC-16/UC-20 命令链：RabbitMQ / Spring AMQP
  Exchange → Queue → Worker → DLX 死信队列
领域事件总线：Kafka（本次课程新增，默认关闭）
  Topic → @KafkaListener → Redis 账本
```

问题：

1. **运维成本**：本机要同时跑 Erlang + RabbitMQ + Kafka（KRaft），compose 里也是两个中间件容器
2. **口径不一致**：命令链用「队列深度」监控，事件链用 Redis 计数器；失败分别是 DLQ 和 DLT
3. **教学定位**：课程分工要求完整讲清 Kafka，两套并存反而让「分区 / offset / 消费组」讲不透
4. **依赖冗余**：`spring-boot-starter-amqp` 与 `spring-kafka` 同时存在，序列化、确认、重试各一套

## 2. 决策

> **移除 `spring-boot-starter-amqp` 与 `RabbitConfig`，把解析/评价命令链整体迁移到 Kafka；
> 命令主题与事件主题共用一个 broker，统一重试、死信、幂等与监控口径。**

Kafka 同时擅长「命令」与「事件」两类语义，区别只在于主题与消费组：命令主题由固定 Worker 组消费并推进业务状态，事件主题由事件账本组消费、可多订阅、可重放。二者共用同一套 `KafkaTemplate` / `@KafkaListener` / `CommonErrorHandler`。

迁移后**不改业务状态机**：`ParseWorker`、`EvaluationWorker` 原有 `onMessage` 方法与 359 个既有单测全部保留，只在前面加一层 Kafka 监听入口负责手动 ack。

## 3. 主题与分区

| 主题 | 分区 | 消费组 | 生产者 | 消费者 |
|---|---|---|---|---|
| `aies.parse.commands` | 3 | `aies-parse-worker-group` | SubmissionService / 补偿 / 重放 | ParseWorker |
| `aies.parse.commands.dlt` | 3 | — | 全局错误处理器 | 人工排查 |
| `aies.eval.commands` | 3 | `aies-eval-worker-group` | ParseWorker / 重评 / 补偿 / 重放 | EvaluationWorker |
| `aies.eval.commands.dlt` | 3 | — | 全局错误处理器 | 人工排查 |
| `aies.submission.events` | 3 | `aies-event-group` | KafkaEventProducer | KafkaEventConsumer |
| `aies.submission.events.dlt` | 3 | — | 全局错误处理器 | 人工排查 |

- 分区数 3：本地单 broker 也能演示「按 key 哈希到不同分区」，`concurrency=2/1` 可并行
- **key = `submissionId`**：同一提交的命令/事件稳定落在同一分区，分区内保序
- 主题由 `KafkaTopicConfig` 的 `NewTopic` Bean 声明，`spring.kafka.admin.auto-create=true` +
  `ApplicationRunner` 调 `KafkaAdmin.initialize()` 双保险创建

## 4. 可靠性设计

**生产端**

- `acks=all` + `enable.idempotence=true`：重试不产生重复写入
- `MqCommandPublisher.sendParse/sendEval` 统一封装 topic 与 key，异步 `whenComplete` 记录 partition/offset 或 nack 错误
- 所有投递都在事务 `afterCommit` 之后，发送失败只记日志、状态留 `PENDING`，由补偿扫描 / 管理端重放恢复

**消费端**

- `AckMode.MANUAL_IMMEDIATE`：处理成功才 `ack.acknowledge()`
- 业务异常由 Worker 内部收敛为 `FAILED` 落库后正常 ack；未捕获异常不 ack
- `DefaultErrorHandler(FixedBackOff(1000L, 2))` 固定退避重试 2 次
- `DeadLetterPublishingRecoverer` 把最终失败记录写入 `record.topic() + ".dlt"`，保留现场
- 幂等：`MqProcessingGuard` 基于 Redis `SET NX PX` 单飞锁 + Worker 状态幂等，兜住「至少一次投递」

## 5. 监控口径：queue depth → consumer lag

RabbitMQ 的 `getQueueInfo().getMessageCount()` 在 Kafka 没有直接等价物。`KafkaQueueMetrics` 用原生 `AdminClient` 换算：

- 主主题：`Σ end offset − Σ 该消费组 committed offset` = consumer lag = 待消费
- 死信主题（无消费组）：`Σ end offset` = 死信条数
- 消费者数：`describeConsumerGroups(groupId).members().size()`
- 每次调用 3 秒超时、完整兜底；broker 不可用返回 `available=false`，`/api/admin/mq/status` 仍返回数据库侧流水

`MqAlertMonitor` 定时巡检，主主题 lag > 100 或死信 ≥ 1 触发告警，状态变化才输出日志。

## 6. 迁移对照表

| 原 RabbitMQ 概念 | 迁移后 Kafka 实现 |
|---|---|
| `aies.parse.exchange` / `aies.parse.queue` / `parse.submit` | 主题 `aies.parse.commands`，key=`submissionId` |
| `aies.eval.exchange` / `aies.eval.queue` / `eval.submit` | 主题 `aies.eval.commands`，key=`submissionId` |
| DLX + `aies.parse.dlq` / `aies.eval.dlq` | 死信主题 `*.dlt`（`DeadLetterPublishingRecoverer`） |
| `RabbitTemplate.convertAndSend` + publisher confirm | `MqCommandPublisher` + `KafkaTemplate.send().whenComplete` |
| `@RabbitListener` + `SimpleRabbitListenerContainerFactory` | `@KafkaListener` + 全局 `CommonErrorHandler`、`concurrency` 属性 |
| `prefetch` / `max-attempts` | 分区并行 + 全局 `FixedBackOff(1000, 2)` |
| `RabbitAdmin#getQueueInfo` 队列深度 | `AdminClient` consumer lag |
| RABBITMQ_HOST / 5672 / guest | KAFKA_BOOTSTRAP_SERVERS / 9092 |

## 7. 条件装配的变化

迁移前事件总线用 `@ConditionalOnProperty(aies.kafka.enabled=true)` 默认关闭，避免没装 Kafka 时启动失败。
迁移后 **Kafka 是主链路，不可关闭**：所有 Kafka Bean 去掉条件装配，`aies.kafka.enabled` 默认改为 `true`
（仅作为状态接口的展示字段保留）。`pom.xml` 中 `spring-boot-starter-amqp` 已删除。

## 8. 验证

- `mvn package` BUILD SUCCESS；`mvn test` **359 个测试全部通过**（含 EmbeddedKafka 契约测试）
- `checkstyle:check` 0 violation
- 实机：`/api/health=200`、`/actuator/health=UP`，`aies.*.commands` / `.events` / `.dlt` 六个主题就绪
- 端到端：发布事件 → `@KafkaListener` 消费 → Redis 账本 → `/api/admin/kafka/status` 指标递增

## 9. 可扩展点（答辩收尾）

- 审计服务订阅同一事件主题写审计日志，不侵入主业务
- 数据大屏订阅事件做实时动态，替代轮询
- 事件重放：Kafka 保留日志，改 offset 可重建 `aies:kafka:*` 账本
- 多 Broker 集群只需改 `KAFKA_BOOTSTRAP_SERVERS`，分区数可扩容
