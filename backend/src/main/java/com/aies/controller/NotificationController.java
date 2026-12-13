package com.aies.controller;

import com.aies.common.Result;
import com.aies.dto.NotificationVO;
import com.aies.security.PrincipalUtils;
import com.aies.service.NotificationService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 站内通知接口：列表 / 未读数 / 单条已读 / 全部已读。
 *
 * <p>通知只对当前登录用户可见，无需额外权限点（登录即可）。</p>
 */
@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
@Validated
public class NotificationController {

    private final NotificationService notificationService;

    @GetMapping
    public Result<List<NotificationVO>> list(
            @RequestParam(value = "size", defaultValue = "30")
            @Min(value = 1, message = "每页条数不能小于1")
            @Max(value = 100, message = "每页条数不能超过100") int size) {
        return Result.success(notificationService.list(PrincipalUtils.current().userId(), size));
    }

    /** 通知中心分页（类型/未读筛选；铃铛下拉继续使用上面的 list） */
    @GetMapping("/page")
    public Result<Page<NotificationVO>> page(
            @RequestParam(value = "page", defaultValue = "1")
            @Min(value = 1, message = "页码不能小于1") long page,
            @RequestParam(value = "size", defaultValue = "20")
            @Min(value = 1, message = "每页条数不能小于1")
            @Max(value = 100, message = "每页条数不能超过100") int size,
            @RequestParam(value = "type", required = false) String type,
            @RequestParam(value = "unread", required = false) Boolean unread) {
        return Result.success(notificationService.page(
                PrincipalUtils.current().userId(), page, size, type, unread));
    }

    @GetMapping("/unread-count")
    public Result<Map<String, Long>> unreadCount() {
        long unread = notificationService.unreadCount(PrincipalUtils.current().userId());
        return Result.success(Map.of("unread", unread));
    }

    @PostMapping("/{id}/read")
    public Result<Integer> markRead(@PathVariable("id") @Positive long id) {
        return Result.success(notificationService.markRead(PrincipalUtils.current().userId(), id));
    }

    @PostMapping("/read-all")
    public Result<Integer> markAllRead() {
        return Result.success(notificationService.markAllRead(PrincipalUtils.current().userId()));
    }

    /** 清空已读：删除本人全部已读通知，返回删除条数 */
    @DeleteMapping("/read")
    public Result<Integer> clearRead() {
        return Result.success(notificationService.clearRead(PrincipalUtils.current().userId()));
    }
}
