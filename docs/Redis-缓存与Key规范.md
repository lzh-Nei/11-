# Redis 缓存与 Key 规范（实现手册）

> 面向课程答辩的「定位代码 + 讲清实现」补充材料。主答辩材料见 `docs/答辩-Redis与Kafka.md`，
> 本文侧重 **每个场景到底怎么读写 Redis、Key 怎么设计、为什么这么设计**。

## 1. 使用的框架与客户端

| 层次 | 选型 | 说明 |
|------|------|------|
| 依赖 | `spring-boot-starter-data-redis` | Spring Boot 3.2.5 自动装配 |
| 客户端 | Lettuce（默认，Netty 连接池） | 未切 Jedis，`spring.data.redis` 走 Lettuce |
| 操作模板 | `StringRedisTemplate` | 全项目统一用字符串模板，值一律 JSON 字符串 |
| 序列化 | Jackson `ObjectMapper` 手动 serialize/deserialize | 不依赖 JDK 序列化，避免跨语言/跨版本坑 |
| 原子操作 | `RedisTemplate.execute(RedisScript, keys, args)` | Lua 脚本，见第 4 节 |
| 连接配置 | `spring.data.redis.host/port` + `${REDIS_HOST}` 环境变量 | 本地默认 `localhost:6379` |

选 `StringRedisTemplate` 而不是 `RedisTemplate<String,Object>` 的理由：所有缓存值都是可读的字符串/JSON，
便于 `redis-cli` 直接排查，答辩演示时可以直接 `GET` / `KEYS` 看到原始值。

## 2. 六个落地点与 Key 规范

| # | 场景 | 代码位置 | Key 格式 | TTL | 读写动作 |
|---|------|----------|----------|-----|----------|
| 1 | 图形验证码 | `service/CaptchaService` | `auth:captcha:{captchaId}` | 5 min | 生成后 `SET`，登录时 `GET` 并校验后删除 |
| 2 | 邮箱验证码 | `service/EmailCodeService` | `auth:email:code:{email}` | 5 min | 发送时 `SET`，校验时比对 |
| 3 | 接口限流 | `common/RateLimiter` | `rate:{dimension}:{identity}` | 窗口时长 | Lua：`INCR` + 首次 `EXPIRE`，原子判定 |
| 4 | 刷新令牌 | `security/JwtService` | `auth:refresh:{userId}` | 7 d | 登录签发时 `SET`，刷新时校验并轮换 |
| 5 | 令牌黑名单 | `security/JwtAuthenticationFilter` | `auth:blacklist:{jti}` | = token 剩余有效期 | 登出时 `SET`，每次请求 `EXISTS` 拦截 |
| 6 | 权限/报表缓存 | `service/ReportQueryService` 等 | `cache:report:{taskId}:{hash}` | 10 min | 查询前 `GET`，命中直接返回；miss 查库回填 |
| 7 | MQ 消费单飞锁 | `service/MqProcessingGuard` | `mq:guard:{messageId}` | 可配置秒数 | `SET NX PX` 抢锁，抢不到即视为重复消息 |
| 8 | Kafka 事件账本（新增） | `service/KafkaEventStore` | `aies:kafka:event:{eventId}` | 24 h | 发布/消费写明细 |
| 8b | Kafka 最近事件列表 | 同上 | `aies:kafka:recent` | — | `LPUSH` + `LTRIM 0 19`，保留最近 20 条 |
| 8c | Kafka 计数器 | 同上 | `aies:kafka:stat:{metric}` | — | `INCR`：published / consumed / duplicate / failed |

命名统一规则：

- 全部小写 + `:` 分层，前缀即业务域（`auth:` / `rate:` / `cache:` / `mq:` / `aies:kafka:`）
- 动态段放在末尾（`{id}` / `{email}` / `{hash}`），便于 `KEYS auth:*` 批量排查
- **每个可过期 Key 必须设 TTL**，验证码类 5 分钟、会话类按 token 剩余寿命、缓存类 10 分钟；
  不设 TTL 的只有「统计计数器」和「最近事件列表」，后者用 `LTRIM` 限长防止无限增长

## 3. 缓存失效策略：事务提交后再删

报表缓存不能「改完数据库立刻删」，否则事务回滚会把缓存提前清掉、或并发读把旧值回填。
项目里用 `TransactionSynchronizationManager.registerSynchronization(...)` 注册 `afterCommit` 回调，
事务**真正提交成功后**才发 `ReportCacheEvictEvent` 清缓存。这一点答辩时值得主动讲，属于可靠性设计。

## 4. 为什么用 Lua

限流的「判断 + 自增 + 设置过期」如果拆成三条命令，在并发下会出现：

```
线程A: INCR -> 1
线程B: INCR -> 2
线程A: EXPIRE key 60     # 若 A 在 INCR 后崩溃，key 永不过期
```

用一段 Lua 交给 Redis 单线程执行，`INCR` 与首次 `EXPIRE` 原子完成，既保证计数准确，
也保证不会出现「无 TTL 的僵尸 Key」。`RateLimiter` 里脚本通过 `DefaultRedisScript` 加载，
返回 `Long` 表示当前窗口内已用次数，与阈值比较后决定是否放行。

## 5. Redis × Kafka 的联动（本次新增）

Kafka 消费者复用 `MqProcessingGuard` 的 Redis 单飞锁做**消费幂等**：

1. `@KafkaListener` 收到 `SubmissionEvent`
2. 以 `eventId` 拼 `mq:guard:{eventId}` 执行 `SET NX PX`
3. 抢到锁 → 正常处理 → `Acknowledgment.acknowledge()` 手动提交 offset
4. 没抢到 → 判定重复投递 → 计数 `aies:kafka:stat:duplicate` 加一，直接 ack 丢弃

消费结果再写回 Redis 账本（`aies:kafka:event:*`、`aies:kafka:recent`、四个计数器），
所以 `GET /api/admin/kafka/status` 不需要查 Kafka，直接读 Redis 就能给出发布/消费/重复/失败四个指标。
**这是「Redis 不只是缓存，也作为轻量可观测存储」的例子**，答辩可作为加分点。

## 6. 排障速查

```bash
redis-cli -h 127.0.0.1 -p 6379 PING
redis-cli -h 127.0.0.1 -p 6379 KEYS "auth:*"
redis-cli -h 127.0.0.1 -p 6379 KEYS "aies:kafka:*"
redis-cli -h 127.0.0.1 -p 6379 LRANGE aies:kafka:recent 0 4
redis-cli -h 127.0.0.1 -p 6379 MGET aies:kafka:stat:published aies:kafka:stat:consumed
```

> 生产环境不要用 `KEYS`（会阻塞），应改用 `SCAN`；本地演示数据量极小，`KEYS` 更直观。
