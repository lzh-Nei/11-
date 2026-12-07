package com.aies.search;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 搜索建议结果。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SuggestPage {

    @Builder.Default
    private List<Suggestion> records = List.of();
    private long tookMs;
    /** mysql / elasticsearch */
    private String engine;
}
