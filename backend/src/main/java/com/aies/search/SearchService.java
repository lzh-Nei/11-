package com.aies.search;

/**
 * 全文检索服务（搜索 + 建议）。
 *
 * <p>实现二选一：ES 开启时装配 {@link EsSearchService}，否则装配
 * {@link MysqlSearchService}（MySQL ngram 全文索引降级链路）。</p>
 */
public interface SearchService {

    /**
     * 全文检索。
     *
     * @param q      关键词（可空，空则直接返回空结果）
     * @param type   all/task/submission/evaluation/user，非法按 all 处理
     * @param size   每页条数，夹在 1~50
     * @param cursor 不透明游标（search_after）
     */
    SearchPage search(String q, String type, int size, String cursor);

    /**
     * 搜索建议。
     *
     * @param q     前缀关键词
     * @param limit 条数，夹在 1~20
     */
    SuggestPage suggest(String q, int limit);
}
