package com.aies.search;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 搜索建议项。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Suggestion {

    private String text;
    /** task/submission/evaluation/user */
    private String type;
    /** 同文本命中数量 */
    private long count;
    private String url;
}
