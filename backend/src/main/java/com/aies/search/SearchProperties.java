package com.aies.search;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 全文检索配置（search.*）。
 *
 * <p>ES 地址与索引名在此绑定；增量轮询周期由 {@code SearchIndexSyncService} 的
 * {@code @Scheduled} 直接读取 {@code search.sync-ms}，本类只承载运行期需要的回看窗口。</p>
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "search")
public class SearchProperties {

    private final Es es = new Es();

    /** 增量回看窗口（秒）：覆盖事务提交时间与上一次轮询水位之间的时间差 */
    private long overlapSeconds = 60;

    @Getter
    @Setter
    public static class Es {
        /** ES 地址，多个用逗号分隔，取第一个 */
        private String uris = "http://127.0.0.1:9200";
        /** 检索索引名 */
        private String index = "aies_search";
    }
}
