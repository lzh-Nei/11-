# ES 全局搜索入门文档

> 面向零基础新人。读完你能理解：这个功能是什么、代码在哪、核心逻辑怎么串、怎么跑起来。

---

## 1. 先建立直觉：Elasticsearch 是什么

用一个比喻：

> ES 就像一个「超快的图书馆索引目录」。你先把一堆资料拆成词条、建好索引；之后搜一个词，它立刻告诉你这词在哪些资料里出现过、哪条最相关。

对比 MySQL 的 `LIKE '%关键词%'`：

| 方式 | 问题 |
|---|---|
| MySQL `LIKE '%x%'` | 前导通配符走不了索引，全表扫描，数据一多就慢 |
| Elasticsearch | 倒排索引 + BM25 打分，天生为全文检索设计 |

**倒排索引**：把「文档里有哪个词」反着存成「哪个词在哪些文档里」。查词时直接定位到文档列表，不用扫全表。

**BM25**：用来算「关键词和文档的相关性得分」，是 TF-IDF 的改进版（词频饱和 + 文档长度归一化），ES 默认用它排序。

---

## 2. 这个功能在项目里做什么

一句话：

> 把任务（task）、提交（submission）、评价（evaluation）、用户（user）四类数据同步进 ES，实现「一个搜索框搜全部」，并且按登录角色做权限收敛，保证每个人只能搜到自己该看的内容。

对外入口只有一个接口：

```
GET /api/search?q=关键词&type=all&size=20&cursor=xxx
```

---

## 3. 代码在哪里

全部集中在后端一个包：`backend/src/main/java/com/aies/search/`

| 文件 | 作用 |
|---|---|
| `SearchController.java` | REST 入口 `GET /api/search` |
| `SearchService.java` | 检索接口 |
| `EsSearchService.java` | 检索实现：查询构造 + 权限过滤 + 分页 + 响应映射 |
| `EsSearchGateway.java` | ES 网关：建索引 + 增删改查 |
| `EsSearchConfig.java` | 装配 ES 官方客户端 |
| `SearchIndexSyncService.java` | 把数据库数据同步进 ES |
| `SearchProperties.java` | `search.*` 配置 |
| `SearchDocument.java` | 写入 ES 的文档格式（写侧） |
| `SearchHit.java` | 返回前端的命中项（读侧） |
| `SearchPage.java` | 分页结果 |
| `SearchSnippets.java` | 摘要截取 |

测试在 `backend/src/test/java/com/aies/search/`。

### 整体架构（数据流）

数据**原本存在 MySQL 数据库里**，但 MySQL 不适合快速搜索。所以系统做了两件事：

```
① 同步（搬运）：定时把 MySQL 里的数据复制一份，搬进 ES
        MySQL 数据库  ──────同步──────▶  ES 索引
                                          │
                                          │ 检索
                                          ▼
② 检索（取货）：你搜索时，从 ES 里把结果按权限取出来（GET /api/search）
```

用「仓库」来理解，更好记：

| 角色 | 是什么 | 比喻 |
|---|---|---|
| MySQL 数据库 | 数据的老家，所有数据都在这里 | 原始台账 |
| 同步 | 定时把数据复制进 ES | 搬运工抄一份货进仓库 |
| ES 索引 | 数据的「搜索副本」，真正干搜索活儿的 | 带快速索引目录的仓库 |
| 检索 | 搜索时从 ES 里取结果 | 你通过窗口要货 |

两条链路：

- **写侧（同步）**：负责把数据搬进 ES —— 对应 `SearchIndexSyncService`
- **读侧（检索）**：负责把数据按权限取出来 —— 对应 `EsSearchService`

---

## 4. 核心概念逐个拆解

### 4.1 索引（Index）和文档（Document）

- **索引** ≈ 数据库里的「表」。项目用一个索引 `aies_search`。
- **文档** ≈ 表里的「一行记录」。一个任务、一条评价，都是索引里的一篇文档。

四类数据通过一个 `entityType` 字段区分类型，文档统一包含这些字段：

| 字段 | 含义 |
|---|---|
| `entityType` | 类型：task / submission / evaluation / user |
| `entityId` | 业务主键 id |
| `title` / `content` | 参与搜索的标题和正文 |
| `url` | 跳转链接 |
| `ownerId` / `classId` / `studentId` / `status` | 权限过滤用 |

### 4.2 中文分词：ngram(2-3)

中文不像英文有空格，机器不知道怎么切词。ngram 的做法是**暴力切片**：

```
「人工智能」→ 人工 / 工智 / 智能 / 人工智 / 工智能
```

这样你搜「智能」也能命中「人工智能」，实现「子串命中」。

- 优点：零插件、简单
- 缺点：索引体积变大、有噪音（后续可换 IK 分词器优化）

对应代码在 `EsSearchGateway.ensureIndex()`。

### 4.3 查询：multi_match + bool

核心查询用 `bool` 组合：

```java
bool.must(m -> m.multiMatch(mm -> mm.query(keyword).fields("title^3", "content")));
```

- `multi_match`：同时在标题和正文里找关键词
- `title^3`：标题命中的权重是正文的 3 倍（标题命中更相关，排前面）
- `must` 参与打分，`filter` 不参与打分（只做是/否过滤，还能缓存）

### 4.4 权限过滤（重点，必懂）

搜索不能越权。核心思想：**把权限做成查询条件，下沉到 ES 查询层**，而不是查出全部再在内存里过滤。

| 角色 | 能看到什么 |
|---|---|
| ADMIN（管理员） | 全部 |
| TEACHER（教师） | 只看自己创建的（`ownerId` = 自己），看不到 user |
| STUDENT（学生） | 本班已发布任务（`status=PUBLISHED` + `classId`）∪ 本人提交/评价（`studentId`），看不到 user |

为什么不下沉就不行：

1. **分页会错乱** —— 查出 100 条再过滤掉 60 条，这一页可能不足 20 条，下一页游标也算不准。
2. **可能越权** —— 无权看的数据被拉到了内存。

对应代码在 `EsSearchService.addVisibilityFilter()`。

### 4.5 分页：search_after

不用 `from/size`（深分页越翻越慢、有 10000 上限），改用 `search_after`：

- 记住「上一页停在哪儿」，下一页直接从那儿之后取，翻到第 100 页也快。
- 代价：只能一页页翻，不能跳页。
- 因此需要**稳定排序**：`_score` 降序 + `entityId` 降序（分数相同时按 id 兜底）。
- 判断下一页：查询时多取 1 条（`size+1`），返回数量 > size 说明还有下一页。

对应代码在 `EsSearchGateway.search()` 和 `EsSearchService.toPage()`。

### 4.6 数据同步（数据怎么进 ES）

DB 是权威数据源，ES 是被动同步的副本，属于**最终一致**（不是强一致）。三个动作：

1. **全量重建**：应用启动后异步把所有数据查出来、清空索引、批量写入。
2. **增量轮询**：每 30 秒查「变更时间 > 水位线」的行写进 ES。
3. **删除清理**：一次 UNION 查出库内所有现存主键，和已知 uid 对比，库里已删的就从 ES 删掉。

防漏数据的关键：**水位线 + 回看窗口（overlap）**，覆盖「事务提交时间」和「轮询时间点」之间的缝隙。

对应代码在 `SearchIndexSyncService`。

### 4.7 降级

ES 挂了不影响主业务：

- 检索侧 catch 异常，返回空结果，不抛 500。
- 同步失败只记日志，不影响应用启动。

对应代码在 `EsSearchService.search()` 的 try-catch。

---

## 5. 一次搜索请求的完整过程

```
① 前端请求 GET /api/search?q=任务&type=all&size=20
② SearchController：关键词超长截断（64 字符）
③ EsSearchService.search()：
     - 关键词为空 → 直接返回空页
     - 构造查询：multi_match(关键词) + 类型过滤 + 权限过滤
④ EsSearchGateway.search()：发给 ES（懒建索引 + search_after 分页）
⑤ 映射结果：文档 → SearchHit（id/type/title/snippet/url/score）
     - snippet 用 SearchSnippets 截取关键词前后 40 字
⑥ 有下一页 → Base64 编码生成 nextCursor
⑦ 返回 SearchPage
```

---

## 6. 关键代码速查

### 查询构造 + 权限（EsSearchService.java）

```java
private Query buildQuery(String keyword, String type) {
    BoolQuery.Builder bool = new BoolQuery.Builder();
    bool.must(m -> m.multiMatch(mm -> mm.query(keyword).fields("title^3", "content")));
    if (!"all".equals(normalizeType(type))) {
        bool.filter(f -> f.term(t -> t.field("entityType").value(normalizeType(type))));
    }
    addVisibilityFilter(bool);
    return bool.build()._toQuery();
}
```

### 中文分词（EsSearchGateway.java）

```java
.tokenizer("ngram_tokenizer",
    t -> t.definition(d -> d.ngram(n -> n.minGram(2).maxGram(3))))
.analyzer("ngram_analyzer", an -> an.custom(cu -> cu.tokenizer("ngram_tokenizer")))
.properties("title", p -> p.text(t -> t.analyzer("ngram_analyzer")))
.properties("content", p -> p.text(t -> t.analyzer("ngram_analyzer")))
```

### 分页排序（EsSearchGateway.java）

```java
client.search(s -> s
    .index("aies_search")
    .query(query)
    .size(size)
    .sort(so -> so.field(f -> f.field("_score").order(SortOrder.Desc)))
    .sort(so -> so.field(f -> f.field("entityId").order(SortOrder.Desc)))
    .searchAfter(searchAfter),
    SearchDocument.class);
```

---

## 7. 怎么跑起来

### 依赖（pom.xml）

```xml
elasticsearch-java            (8.13.4)
elasticsearch-rest-client     (8.13.4)
```

### 配置（application.yml）

```yaml
search:
  es:
    uris: ${SEARCH_ES_URIS:http://localhost:9200}
    index: aies_search
  overlap-seconds: 60
  sync-ms: 30000
```

### 容器（compose-dev.yml）

```yaml
elasticsearch:
  image: elasticsearch:8.13.4
  ports:
    - "9200:9200"
```

启动顺序：先 `docker compose up` 起 ES，再启动后端。ES 没起也不影响后端启动（检索会降级为空结果）。

---

## 8. 常见问题 FAQ

**Q：为什么搜「智能」能命中「人工智能」？**
A：ngram 把「人工智能」切成了「人工 / 工智 / 智能」等片段，搜到片段就能命中。

**Q：老师会不会搜到别的老师的数据？**
A：不会。权限过滤在 ES 查询层就加了 `ownerId = 自己` 的条件。

**Q：数据库删了一条数据，ES 里还在吗？**
A：最多延迟一个同步周期（30 秒），下一轮删除清理会把它从 ES 删掉。最终一致。

**Q：ES 挂了会怎样？**
A：搜索返回空结果，登录、交作业等主业务完全不受影响。

**Q：分页能跳页吗？**
A：不能，search_after 只能一页页翻。这是换来的深分页高性能。

---

## 9. 建议的学习顺序

1. 先读懂第 2 节「做什么」和第 3 节「代码在哪」，建立整体地图。
2. 重点看 `EsSearchService.addVisibilityFilter()` —— 权限过滤是整个功能最有价值的部分。
3. 再看 `EsSearchGateway.search()` —— 理解分页和排序。
4. 最后看 `SearchIndexSyncService` —— 理解数据是怎么进 ES 的。
5. 跑起来后，实际调 `GET /api/search` 观察返回结果。
