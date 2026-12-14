package com.aies.search;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;

/**
 * Elasticsearch 网关（官方 elasticsearch-java 客户端，取代原 OkHttp 直连）。
 *
 * <p>索引 mapping 在首次访问时懒创建：title/content 使用自定义 ngram（2-3）分析器，
 * 兼顾中文子串命中；entityType/entityId/url/status 用 keyword，ownerId/classId/studentId
 * 用 long 支撑权限过滤。调用方异常在上层捕获并降级为空结果，不向前端抛 500。</p>
 */
@Component
@RequiredArgsConstructor
public class EsSearchGateway {

    private final ElasticsearchClient client;
    private final SearchProperties properties;

    private volatile boolean indexReady;

    /** 全文检索：score 降序 + entityId 降序作为稳定 tiebreaker，search_after 游标分页 */
    public SearchResponse<SearchDocument> search(Query query, int size, List<FieldValue> searchAfter)
            throws IOException {
        ensureIndex();
        SearchRequest.Builder request = new SearchRequest.Builder()
                .index(indexName())
                .query(query)
                .size(size)
                // 统计命中总数（供前端显示"共 N 条"）
                .trackTotalHits(t -> t.enabled(true))
                // 第一排序：相关性分数从高到低
                .sort(so -> so.field(f -> f.field("_score").order(SortOrder.Desc)))
                // 第二排序：分数相同时按 entityId 兜底，保证排序稳定（游标分页必须稳定）
                .sort(so -> so.field(f -> f.field("entityId").order(SortOrder.Desc)));
        // 游标：仅当有上一页最后一条时才带 search_after；空数组会被 ES 判为非法参数
        if (searchAfter != null && !searchAfter.isEmpty()) {
            request.searchAfter(searchAfter);
        }
        return client.search(request.build(), SearchDocument.class);
    }

    public void delete(String uid) throws IOException {
        ensureIndex();
        client.delete(d -> d.index(indexName()).id(uid));
    }

    /** 批量写入：把一批文档一次发给 ES。uid（type:id）作为文档 _id，重复写入即覆盖更新 */
    public void bulk(List<SearchDocument> documents) throws IOException {
        if (documents.isEmpty()) {
            return;
        }
        ensureIndex();
        BulkRequest.Builder bulk = new BulkRequest.Builder();
        for (SearchDocument document : documents) {
            bulk.operations(op -> op.index(idx -> idx
                    .index(indexName())
                    .id(document.getUid())   // 固定 _id，同一文档反复同步是"覆盖"而不是"新增"
                    .document(document)));
        }
        client.bulk(bulk.build());
    }

    /** 全量重建前清空索引文档（保留 mapping） */
    public void deleteAll() throws IOException {
        ensureIndex();
        client.deleteByQuery(d -> d.index(indexName())
                .query(q -> q.matchAll(m -> m)));
    }

    /** 懒建索引：首次访问时才创建，已存在同样视为就绪（双重检查避免并发重复建） */
    private void ensureIndex() throws IOException {
        if (indexReady) {
            return;
        }
        synchronized (this) {
            if (indexReady) {
                return;
            }
            boolean exists = client.indices().exists(e -> e.index(indexName())).value();
            if (!exists) {
                client.indices().create(c -> c
                        .index(indexName())
                        // 自定义 ngram 分词：中文没有空格，把词切成连续 2~3 字片段，
                        // 实现"子串命中"——搜"智能"也能命中"人工智能"
                        .settings(s -> s.analysis(a -> a
                                .tokenizer("ngram_tokenizer",
                                        t -> t.definition(d -> d.ngram(n -> n.minGram(2).maxGram(3))))
                                .analyzer("ngram_analyzer",
                                        an -> an.custom(cu -> cu.tokenizer("ngram_tokenizer")))))
                        .mappings(m -> m
                                // keyword：精确匹配（类型、id、链接、状态）
                                .properties("entityType", p -> p.keyword(k -> k))
                                .properties("entityId", p -> p.keyword(k -> k))
                                // text + ngram：全文检索（标题、正文）
                                .properties("title", p -> p.text(t -> t.analyzer("ngram_analyzer")))
                                .properties("content", p -> p.text(t -> t.analyzer("ngram_analyzer")))
                                .properties("url", p -> p.keyword(k -> k))
                                // long：数值字段，用于权限过滤（归属教师/班级/学生）
                                .properties("ownerId", p -> p.long_(l -> l))
                                .properties("classId", p -> p.long_(l -> l))
                                .properties("studentId", p -> p.long_(l -> l))
                                .properties("status", p -> p.keyword(k -> k))));
            }
            indexReady = true;
        }
    }

    private String indexName() {
        return properties.getEs().getIndex();
    }
}
