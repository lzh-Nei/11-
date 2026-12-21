package com.aies.controller;

import com.aies.common.Result;
import com.aies.dto.RecommendResponse;
import com.aies.service.RecommendService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 规则推荐接口（阶段一：学生待办 / 相似任务 / 搜索零结果兜底）。
 *
 * <p>items 为空即无推荐，前端隐藏推荐位；可见性与检索同源，越权数据不会出现。</p>
 */
@RestController
@RequestMapping("/api/recommend")
@RequiredArgsConstructor
public class RecommendController {

    private final RecommendService recommendService;
    private final com.aies.service.RecommendationFeatures features;

    @PreAuthorize("isAuthenticated()")
    @GetMapping("/features/me")
    public Result<java.util.Map<String, Number>> myFeatures() {
        return Result.success(features.summary(com.aies.security.PrincipalUtils.current().userId()));
    }

    /** scene 必填；task_detail 需 objectId，search_empty 可带 q */
    @PreAuthorize("isAuthenticated()") // 必须登录才能访问
    @GetMapping // GET /api/recommend
    public Result<RecommendResponse> recommend(
            @RequestParam("scene") String scene,                 // 推荐场景：student_home/task_detail/search_empty
            @RequestParam(value = "objectId", required = false) Long objectId, // task_detail 场景的任务主键
            @RequestParam(value = "q", required = false) String q,            // search_empty 场景的搜索词
            @RequestParam(value = "limit", required = false, defaultValue = "5") int limit) { // 返回条数，默认 5
        // 控制器只做鉴权与组装返回，业务规则全部在 RecommendService
        return Result.success(recommendService.recommend(scene, objectId, q, limit));
    }
}
