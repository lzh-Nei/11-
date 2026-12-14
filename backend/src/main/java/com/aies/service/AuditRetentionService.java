package com.aies.service;

import com.aies.entity.AuditLog;
import com.aies.mapper.AuditLogMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 审计日志保留期清理（P1）：按天删除超过保留期的 audit_log 记录。
 *
 * <p>审计表只追加会导致长期膨胀，这里提供可配置的保留窗口：
 * {@code audit.retention-days}（默认 180 天，≤0 关闭清理）与
 * {@code audit.retention-cron}（默认每天 03:30）。清理失败只降级 WARN，
 * 不影响其他定时任务与业务。更长时间的归档可在后续版本接入冷桶存储。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuditRetentionService {

    private final AuditLogMapper auditLogMapper;

    /** 保留天数：≤0 表示关闭清理 */
    @Value("${audit.retention-days:180}")
    private int retentionDays;

    /** 每日清理过期审计记录 */
    @Scheduled(cron = "${audit.retention-cron:0 30 3 * * *}")
    public void purgeExpired() {
        if (retentionDays <= 0) { // 保留期≤0：关闭清理功能，直接返回
            log.info("审计保留期清理已关闭（audit.retention-days={}）", retentionDays);
            return;
        }
        LocalDateTime cutoff = LocalDateTime.now().minusDays(retentionDays); // 截止线：现在往前推保留天数
        try {
            // 删除创建时间早于截止线的审计记录
            int deleted = auditLogMapper.delete(new LambdaQueryWrapper<AuditLog>()
                    .lt(AuditLog::getCreateTime, cutoff));
            log.info("审计保留期清理完成: 删除 {} 条（早于 {}，保留 {} 天）",
                    deleted, cutoff, retentionDays);
        } catch (RuntimeException e) {
            // 清理失败只降级告警，不向外抛，避免影响其他定时任务与业务
            log.warn("审计保留期清理失败（不影响业务）: {}", e.getMessage());
        }
    }
}
