# Redis 内存数据库答辩与复验

## 演示顺序

| 考核项 | 展示位置与操作 | 应解释的结果 |
|---|---|---|
| 静态热点和查询热点 | SysConfigService.warmup、AdminRbacService.warmup、ReportQueryService.cached、RecommendService.recommend | 启动后加载两个白名单参数、角色目录和权限字典。报表按用户和视角隔离，推荐按用户、场景、数量及变体隔离。目录不参与鉴权决策。 |
| 公共资源 | compose-dev.yml 的 app、app2 和 redis，CaptchaService.verify | 两个应用实例共享单节点 Redis。验证码通过 Lua 比对成功才删除。共享存储不能提供 Redis 节点故障转移。 |
| 过期 | QueryCacheService.ttl、application.yml | 查询键用配置上限减去 0 至 10% 的随机秒数。认证有效期保持原规则。 |
| 数据一致性 | SysConfigService.apply、AdminRbacService、ReportQueryService.onCacheEvict、RecommendService.onLearnerActivity | 先提交数据库，再删除缓存和相关重建锁。失败进入有限重试队列。登录权限仍走 PermissionCache。 |
| 穿透、击穿、雪崩 | QueryCacheService、RedisCacheIT、QueryCacheServiceTest | 短期缓存正常空结果，锁内二次检查，Lua 校验持有者后写入，随机过期和并发上限保护数据库。 |

## 现场复验

1. 在项目目录执行 `docker exec aies-dev-redis-1 redis-cli ping`，应返回 PONG。执行 `docker exec aies-dev-redis-1 redis-cli info keyspace` 查看键数量和过期数量，不展示验证码、凭证和用户信息。
2. 在 backend 目录执行 `mvn.cmd "-Dtest=RedisCacheIT" test`。该测试连接原项目 127.0.0.1:6380，用两个独立 Lettuce 客户端和两个验证码服务对象，使用模拟图片与随机测试答案，不向真实账号发送验证码。测试键带唯一编号并自动过期。验证并发请求只加载一次、正常空结果复用、旧加载者不能覆盖新结果、失败后释放锁及验证码不能重复使用。
3. 在 backend 执行 `mvn.cmd "-Dtest=QueryCacheServiceTest,RoleAccessTest,ReportQueryServiceTest,RecommendServiceTest" test`，验证异常、限流、重试、事务回调和接口权限。执行 `mvn.cmd test checkstyle:check` 完成常规回归。真实 Redis 测试需单独显式执行。
4. 在 frontend 执行 `node scripts/test-cache-panel.mjs`。测试通过模拟响应验证真实 Vue 组件的零请求、75% 命中率及统计不可用提示。
5. 新版部署后，管理员打开“功能模块 → 系统配置”（/modules?group=ops&child=config）。连续打开同一报表，再刷新概况。对比同一个实例编号的命中、未命中及加载数。GET /api/admin/cache/stats 需要 system:config 权限。现场演示只读取聚合数据。

## 过期和内存

| 数据 | 有效期 |
|---|---|
| 图形、邮件验证码 | 默认 60 秒、300 秒 |
| 权限集合 | 30 分钟 |
| 系统参数、角色目录 | 270 至 300 秒 |
| 权限字典 | 540 至 600 秒 |
| 报表、推荐 | 默认 540 至 600 秒、270 至 300 秒 |
| 空报表、空推荐 | 最长 30 秒，受更低的业务上限约束 |
| 重建锁 | 15 秒，成功发布或异常退出时按持有者释放 |

Compose 的 Redis 最大内存默认开发 256 MiB、生产 80 MiB，分别可用 AIES_REDIS_DEV_MAXMEMORY、AIES_REDIS_PROD_MAXMEMORY 调整。生产容器限制 128 MiB。保留 noeviction，达到上限时新写入可能失败。认证、限流与缓存共享实例，不能随意淘汰令牌黑名单等安全状态。上线前应按峰值、碎片和持久化需求复核容量。当前运行容器未修改。Kafka 最近事件列表按条数裁剪，统计计数长期保留。

## 统计口径与边界

- 统计按应用进程累计，重启归零。首次读取命中数除以首次命中与未命中总和即命中率。锁等待者首次未命中后复用结果仍按首次未命中计。包含预热，不包含认证、限流或 Kafka 的 Redis 操作。
- 互斥等待有上限。单实例最多同时执行 6 个查询加载；超限时拒绝额外回源，推荐可返回空列表。Redis 故障时仅查询缓存允许受限回源，认证不放宽。租约超时可能发生重复计算，旧持有者无法覆盖新数据。
- 删除失败按实例排队，容量 1024，调度间隔 10 秒，每次至多 16 项，每项最多重试 3 次。队列不持久化，重启或重试耗尽时依靠 TTL 最终收敛。跨实例并发不承诺强一致。
- 实际运行中的两个 Docker 后端尚需部署后用指定测试账号进行 HTTP 端到端复验。两个 Redis 客户端的测试不能代替该步骤。
