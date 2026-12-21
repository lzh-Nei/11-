package com.aies.controller;

import com.aies.common.PermissionConstants;
import com.aies.common.Result;
import com.aies.security.PrincipalUtils;
import com.aies.service.LogArchiveService;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 管理员检索两个实例的文件日志。
 * @author Codex
 */
@RestController
@Validated
@RequiredArgsConstructor
public class LogArchiveController {
    private final LogArchiveService archive;

    @PreAuthorize("hasAuthority('" + PermissionConstants.AUDIT_VIEW + "')")
    @GetMapping("/api/admin/logs/archive")
    public Result<LogArchiveService.Page> search(@RequestParam(required = false) LocalDate date,
            @RequestParam(defaultValue = "") @Size(max = 64) String traceId,
            @RequestParam(defaultValue = "") @Size(max = 10) String level,
            @RequestParam(defaultValue = "") @Size(max = 100) String keyword) {
        return Result.success(archive.search(PrincipalUtils.current(), date == null ? LocalDate.now() : date,
                traceId, level, keyword));
    }
}
