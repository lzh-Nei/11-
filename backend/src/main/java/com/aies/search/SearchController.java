package com.aies.search;

import com.aies.common.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 全局全文检索接口（前端按此契约对接）。
 *
 * <p>GET /api/search 与 GET /api/search/suggest；认证由 Security 全局
 * anyRequest().authenticated() + 方法级 @PreAuthorize 双重兜底。
 * q 超长截断为 64 字符，避免恶意长串拖垮 MATCH/LIKE。</p>
 */
@RestController
@RequestMapping("/api/search")
@RequiredArgsConstructor
@Validated
public class SearchController {

    private static final int MAX_QUERY_LENGTH = 64;

    private final SearchService searchService;

    /** 全文检索：q/type/size/cursor → SearchPage */
    @PreAuthorize("isAuthenticated()")
    @GetMapping
    public Result<SearchPage> search(
            @RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "type", required = false, defaultValue = "all") String type,
            @RequestParam(value = "size", required = false, defaultValue = "20") int size,
            @RequestParam(value = "cursor", required = false) String cursor) {
        return Result.success(searchService.search(truncateQuery(q), type, size, cursor));
    }

    /** 搜索建议：q/limit → SuggestPage */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/suggest")
    public Result<SuggestPage> suggest(
            @RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "limit", required = false, defaultValue = "8") int limit) {
        return Result.success(searchService.suggest(truncateQuery(q), limit));
    }

    private static String truncateQuery(String q) {
        if (q == null) {
            return null;
        }
        String trimmed = q.trim();
        return trimmed.length() <= MAX_QUERY_LENGTH
                ? trimmed
                : trimmed.substring(0, MAX_QUERY_LENGTH);
    }
}
