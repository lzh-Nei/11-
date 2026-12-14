# ES 全局搜索 · 代码快速定位目录

> 想找某个功能的代码？按下面表格定位「文件 + 方法名」。在 IDE 里直接搜方法名（或按类名跳转）即可。
> 所有代码都在包 `com.aies.search`，即目录 `backend/src/main/java/com/aies/search/`。

---

## 1. 请求入口（先看这里）

| 功能 | 文件 | 方法 / 位置 |
|---|---|---|
| 接收 `GET /api/search` 请求 | `SearchController.java` | `search()` |
| 登录校验（没登录 401） | `SearchController.java` | `@PreAuthorize` 注解 |
| 关键词去空格 + 截断 64 字符 | `SearchController.java` | `truncateQuery()` |

---

## 2. 检索核心（读侧，最核心）

文件：`EsSearchService.java`

| 功能 | 方法 |
|---|---|
| 检索主流程（入参处理→查询→映射→降级） | `search()` |
| 构造查询：关键词 + 类型 + 权限 | `buildQuery()` |
| **权限过滤（谁能看什么）** | `addVisibilityFilter()` |
| 查学生所属班级 | `studentClassId()` |
| 响应映射 + 生成下一页游标 | `toPage()` |
| 单条 ES 文档 → 返回项 SearchHit | `fromHit()` |
| 类型参数归一化（非法按 all） | `normalizeType()` |
| size 夹取到 1~50 | `clampSize()` |
| 游标编码（sort 值 → Base64） | `encodeCursor()` |
| 游标解码（Base64 → sort 值） | `decodeCursor()` |

---

## 3. ES 交互层（真正和 ES 对话）

文件：`EsSearchGateway.java`

| 功能 | 方法 |
|---|---|
| 发检索请求（排序 + 游标分页） | `search()` |
| 批量写入文档 | `bulk()` |
| 删除单个文档 | `delete()` |
| 清空索引（全量重建前） | `deleteAll()` |
| **懒建索引 + ngram 中文分词** | `ensureIndex()` |

---

## 4. 数据同步（写侧，把数据库数据搬进 ES）

文件：`SearchIndexSyncService.java`

| 功能 | 方法 |
|---|---|
| 启动后异步全量重建 | `run()` |
| 定时增量同步（30 秒一轮） | `incrementalSync()` |
| 全量重建索引 | `reindexAll()` |
| 单类实体增量同步 | `syncChanged()` |
| 分批写入 ES | `bulkAll()` |
| **删除清理（库已删 → ES 删）** | `removeDeleted()` |
| 全量加载四类数据 | `loadAllDocuments()` |
| 任务数据映射 | `mapTask()` |
| 提交数据映射 | `mapSubmission()` |
| 评价数据映射 | `mapEvaluation()` |
| 用户数据映射 | `mapUser()` |
| 四类实体统一配置 | `ENTITIES`（常量） |

---

## 5. 客户端装配

文件：`EsSearchConfig.java`

| 功能 | 方法 |
|---|---|
| 底层 HTTP 客户端 | `esRestClient()` |
| ES 官方客户端（给 gateway 用） | `elasticsearchClient()` |

---

## 6. 数据载体（DTO）

| 文件 | 作用 |
|---|---|
| `SearchDocument.java` | 写入 ES 的文档格式（写侧，含权限字段） |
| `SearchHit.java` | 返回前端的命中项（读侧，对外契约） |
| `SearchPage.java` | 分页结果（records/total/nextCursor/tookMs） |
| `SearchSnippets.java` | 摘要截取（`build()` 方法，取关键词前后 40 字） |

---

## 7. 配置

| 文件 | 作用 |
|---|---|
| `SearchProperties.java` | `search.*` 配置（ES 地址、索引名、回看窗口） |
| `application.yml` | `search:` 配置段（`uris`/`index`/`overlap-seconds`/`sync-ms`） |
| `pom.xml` | ES 依赖（`elasticsearch-java`、`elasticsearch-rest-client`） |
| `compose-dev.yml` | ES 容器（elasticsearch:8.13.4） |

---

## 8. 一次搜索请求，代码怎么串起来

```
① SearchController.search()          接收请求、截断关键词
        ↓ 调用
② EsSearchService.search()          检索主流程
        ↓ 调 buildQuery()
③ EsSearchService.buildQuery()      拼查询（关键词 + 类型 + 权限）
        ↓ 调 addVisibilityFilter()
④ EsSearchService.addVisibilityFilter()  按角色注入权限条件
        ↓ 调 gateway.search()
⑤ EsSearchGateway.search()          发给 ES（排序 + 游标分页）
        ↓ 返回结果
⑥ EsSearchService.toPage()          映射成 SearchPage + 生成游标
        ↓ 返回
⑦ SearchController                  包 Result 返回给前端
```

---

## 9. 数据是怎么进 ES 的（写侧链路）

```
① SearchIndexSyncService.run()            启动时开线程
        ↓
② reindexAll()                           全量重建（加载→清空→批量写→记水位）
        ↓ 之后每 30 秒
③ incrementalSync()                      增量同步（水位线 + 回看窗口）
        ↓
④ syncChanged() × 4                      四类实体各增量一次
        ↓
⑤ removeDeleted()                        对比主键，删掉库已删的文档
```

---

## 10. 想快速看懂，按这个顺序读

1. `SearchController.java` —— 先看请求怎么进来的（最简单）
2. `EsSearchService.java` 的 `addVisibilityFilter()` —— 权限过滤（最有价值）
3. `EsSearchGateway.java` 的 `search()` —— 分页和排序
4. `SearchIndexSyncService.java` —— 数据怎么进 ES
5. 其他 DTO 文件一扫而过即可
