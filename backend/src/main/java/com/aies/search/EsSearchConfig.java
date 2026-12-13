package com.aies.search;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.ElasticsearchTransport;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * ES 官方 Java 客户端装配（对齐 compose elasticsearch:8.13.4）。
 *
 * <p>复用应用 ObjectMapper 作为 JsonpMapper，低层传输走官方 RestClient，
 * 取代原 OkHttp 直连。多个地址时取第一个（单节点开发形态）。</p>
 */
@Configuration
public class EsSearchConfig {

    @Bean(destroyMethod = "close")
    public RestClient esRestClient(SearchProperties properties) {
        return RestClient.builder(HttpHost.create(baseUrl(properties))).build();
    }

    @Bean
    public ElasticsearchClient elasticsearchClient(RestClient restClient, ObjectMapper objectMapper) {
        ElasticsearchTransport transport =
                new RestClientTransport(restClient, new JacksonJsonpMapper(objectMapper));
        return new ElasticsearchClient(transport);
    }

    private static String baseUrl(SearchProperties properties) {
        String uris = properties.getEs().getUris();
        if (uris == null || uris.isBlank()) {
            return "http://127.0.0.1:9200";
        }
        return uris.split(",")[0].trim();
    }
}
