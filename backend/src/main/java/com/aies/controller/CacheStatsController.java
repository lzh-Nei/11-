package com.aies.controller;

import com.aies.common.PermissionConstants;
import com.aies.common.Result;
import com.aies.service.QueryCacheService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 仅暴露当前实例的聚合计数，不返回键或缓存内容。
 * @author Codex
 */
@RestController
@RequiredArgsConstructor
public class CacheStatsController {
    private final QueryCacheService cache;
    private final String instance = java.util.UUID.randomUUID().toString().substring(0, 8);

    @GetMapping("/api/admin/cache/stats")
    @PreAuthorize("hasAuthority('" + PermissionConstants.SYSTEM_CONFIG + "')")
    public Result<Map<String, Object>> stats() {
        Map<String, Object> result = new java.util.LinkedHashMap<>(cache.stats());
        result.put("instance", instance);
        return Result.success(result);
    }
}
