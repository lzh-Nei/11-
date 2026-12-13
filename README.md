# 软件工程第11组

## 项目名称

大学生软件实训教学AI检查评价系统（AIES）

## 项目简介

面向高校软件实训课程，覆盖「教师发布任务 → 学生提交成果 → AI 解析与多维评分 → 教师复核 → 学生查看/申诉 → 报表导出」的完整闭环。支持本地大模型（Ollama）或云端 OpenAI 兼容接口，数据与文件均保留在自有环境。

## 功能概览

| 模块 | 能力 |
|------|------|
| 认证与权限 | 双登录（账号密码 / 邮箱验证码）+ 图形验证码 + 防重放；RBAC（管理员 / 教师 / 学生）；JWT 会话 |
| 任务管理 | 草稿 → 发布 → 关闭状态机；自定义评价指标与权重（合计 100%）；截止提醒；发布后指标锁定 |
| 成果提交 | Word / PDF 上传；MinIO 冷热分层存储；RabbitMQ 异步解析；失败重试与超时补偿 |
| AI 评价 | 提示词版本管理、金标准样本校验、异步多维评分、评价留痕、教师复核与分档 |
| 数据大屏 | 登录即进入；KPI、成绩分布、指标雷达、得分趋势、最近动态；WebSocket + 轮询实时刷新 |
| 报表与申诉 | Excel / PDF 导出、可视化图表、学生申诉与教师处理 |
| 管理端 | 用户 / 角色权限 / 班级管理、审计日志、运行日志、消息队列监控、LLM 与系统配置 |
| 列表交互 | 用户、评价、审计、任务等列表支持表头排序（服务端白名单排序，分页跨页正确） |

## 技术栈

| 层级 | 技术 |
|------|------|
| 前端 | Vue 3 + TypeScript + Vite + Element Plus + Pinia + Vue Router（图表为自绘 SVG，无第三方图表库） |
| 后端 | Java 17 + Spring Boot 3 + MyBatis-Plus + Flyway + Spring Security + JWT |
| 中间件 | MySQL 8 + Redis 7 + RabbitMQ 3 + MinIO |
| 大模型 | OpenAI 兼容协议：DeepSeek API / 本地 Ollama 可切换 |
| 文档处理 | Apache POI、PDFBox 解析；EasyExcel、iText 7 导出 |
| 部署 | Docker Compose + Nginx（单入口） |

## 系统组成

`compose-dev.yml` 一键拉起以下服务：

| 服务 | 职责 |
|------|------|
| nginx | 前端静态资源托管 + API 反向代理，统一入口 8082 |
| app | Spring Boot 应用，业务接口与 WebSocket，8080 |
| mysql | 业务数据库（Flyway 启动自动迁移表结构） |
| redis | 验证码、会话、限流与缓存 |
| rabbitmq | 解析与评价异步队列（含死信队列） |
| minio | 成果文件对象存储（热桶 / 冷桶 / 备份桶） |
| ollama | 本地大模型推理（可切换云端模型） |
| ocr | 图片类成果的文字识别辅助服务 |

## 目录结构

```
11-/
├── backend/          # Spring Boot 后端（Flyway 脚本位于 resources/db/migration）
├── frontend/         # Vue 3 前端
├── docs/             # 需求、设计、开发规范与接口文档
├── samples/          # 演示用作业样本（docx）
├── compose-dev.yml   # 开发环境编排
└── README.md
```

## 快速开始

### 方式一：Docker Compose（推荐）

```powershell
Copy-Item .env.example .env    # 按需修改数据库 / MinIO 密码
docker compose -f compose-dev.yml up -d --build
```

- 访问系统：http://localhost:8082
- 后端健康检查：http://localhost:8080/actuator/health
- 数据库表结构由 Flyway 在应用启动时自动迁移，无需手动执行 SQL

### 方式二：本地开发

```bash
# 前端（开发模式）
cd frontend
npm install
npm run dev        # http://localhost:5173

# 后端（需可用的 MySQL / Redis / RabbitMQ / MinIO）
cd backend
mvn spring-boot:run   # http://localhost:8080
```

## 演示账号

| 角色 | 账号 | 初始密码 |
|------|------|----------|
| 管理员 | admin | Passw0rd |
| 教师 | teacher | Passw0rd |
| 学生 | student | Passw0rd |

演示账号仅用于本地环境，请勿用于生产部署。

## 日志与可观测性

- 统一 SLF4J + Logback：控制台 + 滚动文件（按天 / 100MB 切分，保留 30 天，总量上限 2GB）
- 请求级 traceId（`X-Request-Id`）贯穿日志，慢请求（≥1s）自动打点
- 管理端「日志与审计」：运行日志内存采集（最近 2000 条，5 秒自动刷新）+ 审计日志（操作留痕、敏感字段脱敏、180 天保留）
- 消息队列水位告警与队列监控

## 文档索引

- [需求分析](docs/需求分析.md)
- [开发规范](docs/开发规范.md)
- [认证授权接口文档](docs/认证授权接口文档.md)

## 持续集成

- CI 覆盖 checkstyle、spotbugs、单元测试与覆盖率；PR 触发三绿校验。
- 2026-11-16：PR#1 素材（脚手架 + CI workflow + COMPOSE-DEV）推送 `feature/QQ`，完成首跑与 workflow 修复。

## 小组成员

樊一可、周强强、李则辉、王珂瑞、周洋、阳宇恒

## 个人分支补充说明（feature/Frank110104）

> 本人负责 **Redis 缓存** 与 **Kafka 事件总线**。以下内容只描述该个人分支，不影响 `main` / `feature/QQ`。

### 无 Docker 的本地运行

本机未安装 Docker，改用原生绿色版中间件，提供两个一键脚本：

```bat
start-aies.bat    :: Redis(6379) + RabbitMQ(5672) + 前端 Vite(5173)
start-kafka.bat   :: Kafka 3.7.2 KRaft 单节点(9092)
```

MySQL(3306) 为系统服务无需拉起；后端 8080 由 IDEA 运行 `AiesApplication` 占用。
`frontend/vite.config.ts` 的 `/api` 代理在本地模式下指向 **8080**（Docker Compose 方案为 8082）。

### Kafka 开关

Kafka 为**条件化装配**，默认 `aies.kafka.enabled=false`，没装 Kafka 也能正常启动。
启用方式：IDEA 运行配置「AIES 启动 (含 Kafka)」，或加环境变量 `KAFKA_ENABLED=true`。
开启后新增 4 个接口：`GET /api/admin/kafka/status`、`POST /api/admin/kafka/events`、
`GET /api/admin/kafka/events`、`GET /api/admin/kafka/events/{eventId}`（需 `system:config` 权限）。

> RabbitMQ 仍是原有的解析/评价**命令**队列；Kafka 负责广播**领域事件**，两者并存、职责不同。

### 新增文档索引

- [答辩-Redis与Kafka（主材料）](docs/答辩-Redis与Kafka.md) — 定位代码 / 框架 / 接口 / 技术栈
- [Redis 缓存与 Key 规范](docs/Redis-缓存与Key规范.md)
- [Kafka 事件总线设计（ADR）](docs/Kafka-事件总线设计.md)
- [本地开发环境搭建手册](docs/本地开发环境搭建手册.md)
- [Kafka 本地部署与排障](docs/Kafka-本地部署与排障.md)
- [答辩演示逐字稿](docs/答辩-演示逐字稿.md)
- [提交记录与工作量说明](docs/提交记录-个人工作量.md)
