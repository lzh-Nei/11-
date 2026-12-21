package com.aies.controller;

import com.aies.common.PermissionConstants;
import com.aies.common.Result;
import com.aies.dto.ReturnReasonRequest;
import com.aies.dto.SubmissionReturnVO;
import com.aies.security.PrincipalUtils;
import com.aies.service.SubmissionReturnService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 作业打回流程。教师仅可处理本人发布任务的申请。 */
@RestController
@RequestMapping("/api/submissions")
@RequiredArgsConstructor
public class SubmissionReturnController {
    private final SubmissionReturnService returns;

    @PreAuthorize("hasAuthority('" + PermissionConstants.SUBMISSION_VIEW + "')")
    @GetMapping("/returns")
    public Result<List<SubmissionReturnVO>> list() {
        return Result.success(returns.list(PrincipalUtils.current()));
    }

    @PreAuthorize("hasAuthority('" + PermissionConstants.SUBMISSION_UPLOAD + "')")
    @PostMapping("/{id}/return-request")
    public Result<Void> request(@PathVariable long id, @Valid @RequestBody ReturnReasonRequest request) {
        returns.request(id, request.reason(), PrincipalUtils.current());
        return Result.success();
    }

    @PreAuthorize("hasAuthority('" + PermissionConstants.TASK_EDIT + "')")
    @PostMapping("/returns/{id}/approve")
    public Result<Void> approve(@PathVariable long id) {
        returns.decide(id, true, null, PrincipalUtils.current());
        return Result.success();
    }

    @PreAuthorize("hasAuthority('" + PermissionConstants.TASK_EDIT + "')")
    @PostMapping("/returns/{id}/reject")
    public Result<Void> reject(@PathVariable long id, @Valid @RequestBody ReturnReasonRequest request) {
        returns.decide(id, false, request.reason(), PrincipalUtils.current());
        return Result.success();
    }
}
