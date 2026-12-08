package com.aies.search;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 检索分页结果（search_after 游标分页）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SearchPage {

    @Builder.Default
    private List<SearchHit> records = List.of();
    /** 命中总数（COUNT(*) 口径，仅供前端展示） */
    private long total;
    /** 下一页游标；null 表示没有更多 */
    private String nextCursor;
    private long tookMs;
    /** mysql / elasticsearch */
    private String engine;
}
