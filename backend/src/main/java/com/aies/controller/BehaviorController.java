package com.aies.controller;

import com.aies.common.Result;
import com.aies.dto.BehaviorBatchRequest;
import com.aies.dto.BehaviorBatchResult;
import com.aies.security.PrincipalUtils;
import com.aies.service.BehaviorEventService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 行为埋点上报接口。
 *
 * <p>遥测链路永远返回 200：校验失败只影响 accepted/dropped 计数，
 * 前端静默处理，绝不因埋点失败打断业务操作。</p>
 */
@RestController
@RequestMapping("/api/behavior")
@RequiredArgsConstructor
public class BehaviorController {

    private final BehaviorEventService behaviorEventService;

    /** 批量上报（前端 10 条或 3 秒冲刷一次） */
    @PreAuthorize("isAuthenticated()")
    @PostMapping("/batch")
    public Result<BehaviorBatchResult> batch(@RequestBody(required = false) BehaviorBatchRequest request) {
        return Result.success(behaviorEventService.record(request, PrincipalUtils.current()));
    }
}
