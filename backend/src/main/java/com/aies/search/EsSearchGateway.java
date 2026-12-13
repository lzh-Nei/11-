package com.aies.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

/**
 * Elasticsearch REST 网关（OkHttp 直连，不引入 elasticsearch-java 依赖）。
 *
 * <p>索引 mapping 在首次访问时懒创建：title/content 使用自定义 ngram（2-3）分析器，
 * 兼顾中文子串命中；entityType/entityId/url/status 用 keyword，ownerId/classId/studentId
 * 用 long 支撑权限过滤。任何调用方异常都在上层捕获并降级为空结果，不向前端抛 500。</p>
 */
@Component
@RequiredArgsConstructor
public class EsSearchGateway {

    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    private static final String MAPPING = """
            {
              "settings": {
                "analysis": {
                  "tokenizer": {
                    "ngram_tokenizer": {"type": "ngram", "min_gram": 2, "max_gram": 3}
                  },
                  "analyzer": {
                    "ngram_analyzer": {"type": "custom", "tokenizer": "ngram_tokenizer"}
                  }
                }
              },
              "mappings": {
                "properties": {
                  "entityType": {"type": "keyword"},
                  "entityId": {"type": "keyword"},
                  "title": {"type": "text", "analyzer": "ngram_analyzer"},
                  "content": {"type": "text", "analyzer": "ngram_analyzer"},
                  "url": {"type": "keyword"},
                  "ownerId": {"type": "long"},
                  "classId": {"type": "long"},
                  "studentId": {"type": "long"},
                  "status": {"type": "keyword"}
                }
              }
            }
            """;

    private final SearchProperties properties;
    private final ObjectMapper objectMapper;

    private final OkHttpClient httpClient = new OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(3))
            .readTimeout(Duration.ofSeconds(5))
            .writeTimeout(Duration.ofSeconds(5))
            .build();

    private volatile boolean indexReady;

    /** 懒建索引：已存在（400 resource_already_exists）同样视为就绪 */
    private void ensureIndex() throws IOException {
        if (indexReady) {
            return;
        }
        synchronized (this) {
            if (indexReady) {
                return;
            }
            Request request = new Request.Builder()
                    .url(baseUrl() + "/" + indexName())
                    .put(RequestBody.create(MAPPING, JSON))
                    .build();
            try (Response response = httpClient.newCall(request).execute()) {
                if (response.isSuccessful() || response.code() == 400) {
                    indexReady = true;
                } else {
                    throw new IOException("ES 建索引失败 HTTP " + response.code());
                }
            }
        }
    }

    public JsonNode search(JsonNode body) throws IOException {
        ensureIndex();
        return post("/" + indexName() + "/_search", body.toString());
    }

    public void delete(String uid) throws IOException {
        ensureIndex();
        Request request = new Request.Builder()
                .url(baseUrl() + "/" + indexName() + "/_doc/" + uid)
                .delete()
                .build();
        try (Response response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful() && response.code() != 404) {
                throw new IOException("ES 删除文档失败 HTTP " + response.code());
            }
        }
    }

    public void bulk(List<JsonNode> documents) throws IOException {
        if (documents.isEmpty()) {
            return;
        }
        ensureIndex();
        StringBuilder ndjson = new StringBuilder();
        for (JsonNode document : documents) {
            ndjson.append("{\"index\":{\"_id\":\"")
                    .append(document.path("uid").asText())
                    .append("\"}}\n")
                    .append(document)
                    .append('\n');
        }
        post("/" + indexName() + "/_bulk", ndjson.toString());
    }

    /** 全量重建前清空索引文档（保留 mapping） */
    public void deleteAll() throws IOException {
        ensureIndex();
        post("/" + indexName() + "/_delete_by_query?refresh=true",
                "{\"query\":{\"match_all\":{}}}");
    }

    private JsonNode post(String path, String body) throws IOException {
        Request request = new Request.Builder()
                .url(baseUrl() + path)
                .post(RequestBody.create(body, JSON))
                .build();
        try (Response response = httpClient.newCall(request).execute()) {
            String payload = response.body() == null ? "" : response.body().string();
            if (!response.isSuccessful()) {
                throw new IOException("ES 请求失败 HTTP " + response.code() + ": " + payload);
            }
            return payload.isEmpty() ? objectMapper.createObjectNode() : objectMapper.readTree(payload);
        }
    }

    private String indexName() {
        return properties.getEs().getIndex();
    }

    private String baseUrl() {
        String uris = properties.getEs().getUris();
        if (uris == null || uris.isBlank()) {
            return "http://127.0.0.1:9200";
        }
        return uris.split(",")[0].trim();
    }
}
