# 软件工程第11组

## 项目名称

大学生软件实训教学AI检查评价系统（AIES）

## 项目简介

面向高校软件实训课程，覆盖「教师发布任务 → 学生提交成果 → AI 解析与多维评分 → 教师复核 → 学生查看/申诉 → 报表导出」的完整闭环。大模型可切换本地 Ollama 或云端 OpenAI 兼容接口（DeepSeek），数据与文件均保留在自有环境。

## 功能概览

| 模块 | 能力 |
|------|------|
| 认证与权限 | 双登录（账号密码 / 邮箱验证码）+ 图形验证码 + 防重放；RBAC（管理员 / 教师 / 学生）；JWT 双令牌；禁用账号即时下线 |
| 任务管理 | 草稿 → 发布 → 关闭状态机；自定义评价指标与权重（合计 100%）；截止提醒；发布后指标锁定 |
| 成果提交 | Word / PDF 上传；MinIO 冷热分层存储；Kafka 异步解析；失败重试、超时补偿与运维重放 |
| AI 评价 | 提示词版本管理、金标准样本校验、异步多维评分、评价版本留痕、教师复核与分档 |
| 全文检索 | Elasticsearch（BM25 排序 + `search_after` 游标分页），按角色注入可见性过滤 |
| 智能推荐 | 基于行为埋点的任务推荐，按班级缓存并在任务变更时失效 |
| 数据大屏 | 登录即进入；KPI、成绩分布、指标雷达、得分趋势、最近动态；WebSocket + 轮询实时刷新 |
| 报表与申诉 | 报表聚合（Redis 缓存 + 强制刷新）、CSV 导出（同步/异步任务）、学生申诉与教师处理 |
| 管理端 | 用户 / 角色权限 / 班级管理、审计日志、运行日志、消息队列监控与重放、LLM 与系统配置 |
| 列表交互 | 用户、评价、审计、任务等列表支持表头排序（服务端白名单排序，分页跨页正确） |

## 技术栈

| 层级 | 技术 |
|------|------|
| 前端 | Vue 3 + TypeScript + Vite + Element Plus + Pinia + Vue Router（图表为自绘 SVG，无第三方图表库） |
| 后端 | Java 17 + Spring Boot 3 + MyBatis-Plus + Flyway + Spring Security + JWT |
| 中间件 | MySQL 8 + Redis 7 + Kafka 3.7 + MinIO + Elasticsearch 8 |
| 大模型 | OpenAI 兼容协议：DeepSeek API / 本地 Ollama 可切换（运行参数存 `llm_config`，API Key AES-GCM 加密） |
| 文档处理 | Apache POI（docx）、PDFBox（pdf）解析；报表导出为 UTF-8 BOM CSV |
| 部署 | Docker Compose + Nginx（单入口，含限流与 WebSocket 反代） |

## 系统组成

`compose-dev.yml` 一键拉起以下服务（`compose-prod.yml` 为云服务器覆盖层，见「生产部署」）：

| 服务 | 职责 |
|------|------|
| nginx | 前端静态资源托管 + API / WebSocket 反向代理 + 网关限流 |
| app | Spring Boot 应用，业务接口与 WebSocket |
| mysql | 业务数据库（Flyway 启动自动迁移表结构） |
| redis | 验证码、会话、限流、报表与推荐缓存 |
| kafka | 解析/评价命令、领域事件与死信主题（KRaft 单节点） |
| minio | 成果文件对象存储（热桶 / 冷桶 / 备份桶） |
| elasticsearch | 全文检索索引（增量同步任务与提交/评价文档） |
| ollama | 本地大模型推理（生产切换云端 API 后移除） |
| ocr | 图片类成果的文字识别辅助服务（生产按需移除） |

端口：开发环境统一入口 `8082`（nginx），直连后端 `8080`；生产环境 `80/443`（nginx）+ `9000`（MinIO 签名 URL）。

## 目录结构

```
11-/
├── backend/            # Spring Boot 后端（Flyway 脚本位于 resources/db/migration）
├── frontend/           # Vue 3 前端
├── docs/               # 需求、设计、开发规范与接口文档
├── docker/nginx/       # nginx 配置与本地自签证书脚本
├── samples/            # 演示用作业样本（docx）
├── compose-dev.yml     # 开发环境编排
├── compose-prod.yml    # 生产覆盖层（内存收敛、移除 ollama/ocr、只暴露 80/443/9000）
├── deploy.sh           # 云服务器初始化 + 启动校验脚本（Ubuntu）
└── README.md
```

## 快速开始

### 方式一：Docker Compose（推荐）

```bash
# 1) 先构建产物（compose 挂载的是构建结果，不是源码）
cd backend  && mvn clean package          # → target/aies-server-1.0.0.jar
cd frontend && npm install && npm run build   # → dist/

# 2) 准备环境变量与证书（两者均被 .gitignore 排除）
cp .env.example .env
powershell -File docker/nginx/gen-cert.ps1    # 生成 nginx 本地自签证书

# 3) 启动
docker compose -f compose-dev.yml up -d
```

- 访问系统：http://localhost:8082
- 健康检查：http://localhost:8080/actuator/health（直连）或 http://localhost:8082/api/health（经 nginx）
- 数据库表结构由 Flyway 在应用启动时自动迁移，无需手动执行 SQL

### 方式二：本地开发

```bash
# 前端（开发模式，/api 与 /ws 代理到 8082）
cd frontend
npm install
npm run dev        # http://localhost:5173

# 后端（需可用的 MySQL / Redis / Kafka / MinIO / Elasticsearch）
cd backend
mvn spring-boot:run   # http://localhost:8080
```

## 演示账号

| 角色 | 账号 | 初始密码 |
|------|------|----------|
| 管理员 | admin | Aies@123456 |
| 教师 | teacher | Aies@123456 |
| 学生 | student | Aies@123456 |

演示账号仅存在于开发库，请勿用于生产部署。

## 生产部署要点

```bash
# 1) 本地打包，上传 backend/target/*.jar、frontend/dist、compose-*.yml、docker/nginx、.env 到服务器
# 2) 服务器上生成 nginx 证书（certs 不入库）
mkdir -p docker/nginx/certs && cd docker/nginx/certs
openssl req -x509 -nodes -newkey rsa:2048 -days 365 -keyout aies.key -out aies.crt \
  -subj "/CN=localhost" -addext "subjectAltName=DNS:localhost,IP:127.0.0.1"
# 3) 按 .env.prod.example 填 6 项必填变量后执行
cp .env.prod.example .env && vim .env
sudo bash deploy.sh
```

必读注意项：

- `.env` 必填：`MYSQL_PASSWORD`、`JWT_SECRET`（≥64 字节）、`MINIO_ROOT_PASSWORD`、`MINIO_PUBLIC_ENDPOINT`（公网地址，写成 localhost 会导致下载/预览全部失败）、`RABBITMQ_USER/PASSWORD`、`AI_CONFIG_SECRET`。
- `AI_CONFIG_SECRET` 更换后，`llm_config` 中已存的 API Key 无法解密，需在管理端「AI 配置」重新录入。
- 迁移脚本只播种角色与权限，**不创建业务账号**：新库首次部署需手工插入一个管理员（密码用 BCrypt 哈希），登录后立即改密。
- `SMTP_HOST` 为空时邮箱验证码走模拟发送（验证码回显），公网开放注册前务必配置 SMTP。
- 生产覆盖层移除 ollama 与 ocr：需使用云端 LLM；扫描件 PDF 无法解析（文本型 PDF / docx 正常）。
- 云控制台防火墙只放行 22 / 80 / 443 / 9000；Compose 需 ≥ 2.24（`!reset` / `!override`）。

## 日志与可观测性

- 统一 SLF4J + Logback：控制台 + 滚动文件（按天 / 100MB 切分，保留 30 天，总量上限 2GB）
- 请求级 traceId（`X-Request-Id`）贯穿日志，慢请求（≥1s）自动打点
- 管理端「日志与审计」：运行日志内存采集（最近 2000 条，5 秒自动刷新）+ 审计日志（操作留痕、敏感字段脱敏、180 天自动清理）
- 队列监控与告警：积压/死信超阈值告警；broker 断开升级为 ERROR；近 30 分钟评价失败纳入告警
- 健康检查：`/actuator/health` 覆盖数据库、Redis、Kafka 等依赖，异常时返回 503

## 文档索引

- [需求分析](docs/需求分析.md)
- [开发规范](docs/开发规范.md)
- [认证授权接口文档](docs/认证授权接口文档.md)
- [接口测试说明](docs/接口测试说明.md)

## 测试

| 层次 | 内容 | 命令 |
| --- | --- | --- |
| 单元测试 | JUnit 5 + Mockito + AssertJ，共 406 条：service 逻辑分支、controller 契约形状、全局异常映射 | `cd backend && mvn test` |
| 静态检查 | Checkstyle（error 阻塞）、SpotBugs（High 阻塞） | `mvn checkstyle:check` |
| 接口黑盒测试 | 57 条 HTTP 用例：认证、RBAC 越权、聊天、搜索、推荐、日志、报表、任务提交 | 见 [接口测试说明](docs/接口测试说明.md) |

控制器单测用 `MockMvcBuilders.standaloneSetup` 挂载 `ApiExceptionHandler`，不启动 Spring 容器，单类耗时约 5 秒；方法级参数校验（`@Min` / `@Max` / `@Positive`）通过 Bean Validation 的 `forExecutables().validateParameters` 直接断言，参数提示文案可回归。

## 持续集成

- GitHub Actions（`.github/workflows/ci.yml`）：checkstyle（error 阻塞）、spotbugs（High 阻塞）、单元测试 + JaCoCo 报告、敏感词/密钥扫描、前端 `npm run build`。
- 当前单测规模 406 条，`mvn test` 全绿。

## 小组成员

樊一可、周强强、李则辉、王珂瑞、周洋、阳宇恒

## 个人分支补充说明（feature/Frank110104）

> 本人负责 **Redis 缓存** 与 **Kafka 事件总线**。以下内容只描述该个人分支，不影响 `main` / `feature/QQ`。

### 无 Docker 的本地运行

本机未安装 Docker，改用原生绿色版中间件，提供两个一键脚本：

```bat
start-aies.bat    :: Redis(6379) + Kafka(9092) + 前端 Vite(5173) 一键拉起
start-kafka.bat   :: 单独启动 Kafka 3.7.2 KRaft 单节点(9092)
```

MySQL(3306) 为系统服务无需拉起；后端 8080 由 IDEA 运行 `AiesApplication` 占用。
`frontend/vite.config.ts` 的 `/api` 代理在本地模式下指向 **8080**（Docker Compose 方案为 8082）。

### Kafka 异步链路

项目**全部异步链路统一使用 Kafka**（已移除 RabbitMQ / Spring AMQP）：
解析命令 `aies.parse.commands`、评价命令 `aies.eval.commands`、领域事件 `aies.submission.events`，
失败重试 2 次后进入对应 `.dlt` 死信主题。默认 `aies.kafka.enabled=true`，
`KAFKA_BOOTSTRAP_SERVERS` 默认 `localhost:9092`。

事件总线提供 4 个接口：`GET /api/admin/kafka/status`、`POST /api/admin/kafka/events`、
`GET /api/admin/kafka/events`、`GET /api/admin/kafka/events/{eventId}`（需 `system:config` 权限）；
命令链监控沿用 `GET /api/admin/mq/status`（现按 Kafka consumer lag 统计）。

> 同一 broker 上「命令主题」驱动 Worker，「事件主题」广播已发生的事实，
> 消费幂等统一由 Redis 单飞锁兜底。

### 新增文档索引

- [答辩-Redis与Kafka（主材料）](docs/答辩-Redis与Kafka.md) — 定位代码 / 框架 / 接口 / 技术栈
- [Redis 缓存与 Key 规范](docs/Redis-缓存与Key规范.md)
- [Kafka 事件总线设计（ADR）](docs/Kafka-事件总线设计.md)
- [本地开发环境搭建手册](docs/本地开发环境搭建手册.md)
- [Kafka 本地部署与排障](docs/Kafka-本地部署与排障.md)
- [答辩演示逐字稿](docs/答辩-演示逐字稿.md)
- [提交记录与工作量说明](docs/提交记录-个人工作量.md)
