package com.aies.search;

/**
 * 全文检索服务。
 *
 * <p>唯一实现为 {@link EsSearchService}（Elasticsearch）。</p>
 */
public interface SearchService {

    /**
     * 全文检索。
     *
     * @param q      关键词（可空，空则直接返回空结果）
     * @param type   all/task/submission/evaluation/user，非法按 all 处理
     * @param size   每页条数，夹在 1~50
     * @param cursor 不透明游标（search_after）
     *
     * @return 命中的文档和分页游标
     */
    SearchPage search(String q, String type, int size, String cursor);
}
