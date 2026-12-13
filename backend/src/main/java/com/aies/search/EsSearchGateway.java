package com.aies.search;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.BulkRequest;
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
        return client.search(s -> s
                        .index(indexName())
                        .query(query)
                        .size(size)
                        .trackTotalHits(t -> t.enabled(true))
                        .sort(so -> so.field(f -> f.field("_score").order(SortOrder.Desc)))
                        .sort(so -> so.field(f -> f.field("entityId").order(SortOrder.Desc)))
                        .searchAfter(searchAfter),
                SearchDocument.class);
    }

    public void delete(String uid) throws IOException {
        ensureIndex();
        client.delete(d -> d.index(indexName()).id(uid));
    }

    public void bulk(List<SearchDocument> documents) throws IOException {
        if (documents.isEmpty()) {
            return;
        }
        ensureIndex();
        BulkRequest.Builder bulk = new BulkRequest.Builder();
        for (SearchDocument document : documents) {
            bulk.operations(op -> op.index(idx -> idx
                    .index(indexName())
                    .id(document.getUid())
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

    /** 懒建索引：已存在同样视为就绪 */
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
                        .settings(s -> s.analysis(a -> a
                                .tokenizer("ngram_tokenizer",
                                        t -> t.definition(d -> d.ngram(n -> n.minGram(2).maxGram(3))))
                                .analyzer("ngram_analyzer",
                                        an -> an.custom(cu -> cu.tokenizer("ngram_tokenizer")))))
                        .mappings(m -> m
                                .properties("entityType", p -> p.keyword(k -> k))
                                .properties("entityId", p -> p.keyword(k -> k))
                                .properties("title", p -> p.text(t -> t.analyzer("ngram_analyzer")))
                                .properties("content", p -> p.text(t -> t.analyzer("ngram_analyzer")))
                                .properties("url", p -> p.keyword(k -> k))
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
