# Kafka 事件总线设计说明（ADR）

> 本文记录「为什么在已有 RabbitMQ 的项目里再加 Kafka」以及具体设计取舍，
> 用于答辩时回答「两套消息队列会不会重复造轮子」这类追问。

## 1. 背景与问题

原项目只有一条异步链：**RabbitMQ / Spring AMQP**，用于 UC-16 的作业解析：

```
上传作业(PENDING) → 投递 ParseMessage → worker 置 QUEUED → 解析 SUCCESS / FAILED
```

这条链本质是 **命令（Command）**：生产者明确要求消费者「去把这份作业解析掉」，
需要路由、优先级、失败重试、死信队列，RabbitMQ 的 Exchange/Queue/DLX 模型非常合适。

但课程分工要求覆盖 Kafka，而 Kafka 擅长的是另一类语义：**事件（Event）**——
「某件事已经发生了，谁关心谁订阅」。两者不是替代关系，而是互补。

## 2. 决策

> **保留 RabbitMQ 处理命令，新增 Kafka 广播领域事件；Kafka 模块默认关闭，通过配置开关启用。**

新增的事件是 `SubmissionEvent`（`SUBMITTED` 等），在 `SubmissionService` 事务 `afterCommit` 之后旁路发布，
不改动原有 RabbitMQ 投递逻辑，因此**不影响现有解析链路，也不破坏 359 个既有测试**。

| 维度 | RabbitMQ（原有） | Kafka（新增） |
|------|------------------|---------------|
| 语义 | 命令：让消费者干活 | 事件：告知已发生的事实 |
| 模型 | Exchange → Queue → Consumer，消费后删除 | Topic 分区日志，可重放、可多订阅 |
| 顺序 | 队列内有序 | 分区内有序（按 `submissionId` 作 key） |
| 典型消费者 | 解析 Worker、评价 Worker | 事件账本、后续可扩展的审计/通知/大屏 |
| 是否可关闭 | 否（业务强依赖） | 是（`aies.kafka.enabled=false`） |
| 失败处理 | DLX 死信队列 | `DefaultErrorHandler` 重试 2 次 → DLT 主题 |

## 3. 主题与分区

| 配置项 | 默认值 | 说明 |
|--------|--------|------|
| `aies.kafka.topic` | `aies.submission.events` | 主事件主题，3 分区 |
| `aies.kafka.dlt-topic` | `aies.submission.events.dlt` | 死信主题，3 分区 |
| `aies.kafka.auto-create` | `true` | 应用启动时由 `KafkaAdmin` + `NewTopic` 自动建 |
| `spring.kafka.consumer.group-id` | `aies-submission-event-group` | 消费组 |
| `spring.kafka.listener.ack-mode` | `manual` | 手动 ack，处理完才提交 offset |

分区数取 3 的理由：本地单 Broker 下也能演示「按 key 哈希到不同分区」，
同时 `concurrency=2` 的消费者可以并行；按 `submissionId` 作消息 key，
保证**同一份作业的事件始终落在同一分区**，从而保序。

`KafkaTopicConfig` 里用 `ApplicationRunner` 在启动阶段触发 `KafkaAdmin` 初始化主题，
避免首次发布时才被动创建导致时序问题。

## 4. 可靠性设计

生产端：

- `acks=all` + `enable.idempotence=true`：即使重试也不会写重复消息
- 发送时带 `eventId`（UUID），作为消费端幂等依据
- 发布结果写 Redis 账本，便于接口观测

消费端：

- `Acknowledgment.acknowledge()` **手动提交**，处理成功才推进 offset
- `MqProcessingGuard` 基于 Redis `SET NX PX` 做单飞锁，重复投递直接 ack 并计入 `duplicate`
- `DefaultErrorHandler` + `FixedBackOff(0L, 2)`：失败重试 2 次后由 `DeadLetterPublishingRecoverer` 写入 `.dlt`
- 消费明细（partition / offset / result）落 Redis `aies:kafka:event:{eventId}`

## 5. 条件化装配

所有新增 Bean 都标了：

```java
@ConditionalOnProperty(prefix = "aies.kafka", name = "enabled", havingValue = "true")
```

包括 `KafkaTopicConfig`、`KafkaEventProducer`、`KafkaEventConsumer`、
`KafkaEventStore`、`KafkaEventController`。

这样 **没装 Kafka 的同学 clone 下来照样能跑**：默认 `enabled=false`，Spring 容器不会创建
`KafkaTemplate` 相关 Bean，`/actuator/health` 仍是 UP，日志无连接报错。
启用只需环境变量 `KAFKA_ENABLED=true`（或 `--aies.kafka.enabled=true`）。

## 6. 消息契约

```json
{
  "eventId": "9f1c...",
  "submissionId": 42,
  "studentId": 7,
  "taskId": 3,
  "eventType": "SUBMITTED",
  "occurredAt": "2026-12-13T10:15:30+08:00"
}
```

- 序列化：Spring Kafka `JsonSerializer` / `JsonDeserializer`，`@JsonIgnoreProperties(ignoreUnknown = true)` 保证向后兼容
- Key：`submissionId`（字符串），用于分区保序
- 类型 erasure 处理：消费者配置 trusted packages 为 `com.aies.model`

## 7. 与 Redis 的关系

Kafka 负责「传输」，Redis 负责「观测与幂等」：
消费幂等锁、`aies:kafka:stat:*` 四个计数器、`aies:kafka:recent` 最近事件列表全在 Redis。
因此 `GET /api/admin/kafka/status` 无需连 Kafka 即可返回发布/消费/重复/失败指标，
演示时可以直接 `redis-cli` 展示账本。

## 8. 可扩展点（答辩收尾可讲）

- 审计服务订阅同一 Topic 写审计日志，不侵入主业务
- 数据大屏订阅事件做实时动态，替代现在的轮询
- 事件重放：Kafka 保留日志，可重建 `aies:kafka:*` 账本
- 换多 Broker 集群只需改 `bootstrap-servers`，分区数可扩容
