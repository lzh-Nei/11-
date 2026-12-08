package com.aies.search;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 全文检索配置（search.*）。
 *
 * <p>本地无 Elasticsearch/Canal，因此两者均默认关闭，默认走 MySQL ngram 全文索引降级链路；
 * 配置开关打开后分别装配 ES 检索实现与 Canal 增量同步客户端。</p>
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "search")
public class SearchProperties {

    private final Es es = new Es();
    private final Canal canal = new Canal();

    @Getter
    @Setter
    public static class Es {
        /** ES 开关（默认 false：走 MySQL FULLTEXT 降级链路） */
        private boolean enabled = false;
        /** ES 地址，多个用逗号分隔，取第一个 */
        private String uris = "http://127.0.0.1:9200";
        /** 检索索引名 */
        private String index = "aies_search";
    }

    @Getter
    @Setter
    public static class Canal {
        /** Canal 开关（默认 false） */
        private boolean enabled = false;
        private String host = "127.0.0.1";
        private int port = 11111;
        private String destination = "example";
        private String username = "";
        private String password = "";
    }
}
